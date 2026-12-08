# SPDX-License-Identifier: GPL-3.0-or-later
"""Run with python -B audit_guest.py. Anonymous, read-only audit of published pages/JS.
No playback API, license, key, segment, account, cookie, or challenge requests.
"""
import json
import re
import shutil
import subprocess
from html.parser import HTMLParser
from urllib.parse import unquote, urljoin, urlsplit


PAGES = {
    "RetroCrush": ("https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type=",
                   "https://www.retrocrush.tv/details/DMR00001413/Astro-Boy-(1963)"),
    "Midnight Pulp": ("https://www.midnightpulp.com/watch/TFD00001092/Santa-Claus-Conquers-the-Martians?vod_type=",
                      "https://www.midnightpulp.com/details/TFD00001092/Santa-Claus-Conquers-the-Martians"),
}
DRM = re.compile(r"drm|encrypt|widevine|playready|fairplay|licen[sc]e", re.I)
MEDIA = re.compile(r"stream|playback|watch|movie|episode|manifest|video|playURL|licen[sc]e|drm", re.I)
CONFIG = re.compile(r"^(?:drmScheme|drm_policy|encrypt_drm|drm_enabled|drm_type|is_drm|content_drm|vod_type|"
                    r"is_free|is_premium|free|avod|is_avod|is_svod|business_model|subscription_type)$", re.I)
SAFE_FLAG = re.compile(r"true|false|yes|no|y|n|on|off|none|null|clear|widevine|fairplay|playready|"
                       r"wv|fp|pr|cenc|cbcs|hls|dash|aes|aes-128|sample-aes|free|premium|avod|svod|[0-9]{1,2}", re.I)
SENSITIVE = re.compile(r"auth|token|cookie|secret|password|profile|account|private|header|key$", re.I)
ANCHOR = re.compile(r"registerRequestFilter|licenseXhrSetup|getLicense\s*[:=(]|getLicenseRequest|"
                    r"licenseRequestHeaders|licenseHeaders|widevineLicenseUrl|"
                    r"(?:RequestType\.)LICENSE\b|setLicenseRequestHeaders|licenseRequestFilter", re.I)
WORDS = set("if else return function async await this null true false let const var new headers method credentials "
            "include omit same-origin withCredentials allowCrossSiteCredentials Authorization Bearer Cookie POST GET "
            "fetch xhr open setRequestHeader request response registerRequestFilter getNetworkingEngine RequestType "
            "LICENSE NETWORKING setLicenseRequestHeaders getLicense getLicenseRequest licenseXhrSetup keySystems "
            "drm servers licenseUrl licenseServerUrl widevine com.widevine.alpha DRM LICENSE_REQUEST accessToken "
            "token jwt ironCookie octet-stream application/octet-stream MediaKeyMessageEvent".lower().split())
LEX = re.compile(r'''("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)|([A-Za-z_$][\w$]*)|(\d+)|(\S)''')
CAPTCHA = re.compile(r"<title[^>]*>\s*(?:just a moment|access denied|attention required|verify you)|/cdn-cgi/challenge-platform/", re.I)


class Stop(Exception):
    pass


class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.next_json, self.scripts, self.in_next = [], [], False

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "script":
            self.in_next = attrs.get("id") == "__NEXT_DATA__"
            if attrs.get("src"):
                self.scripts.append(attrs["src"])

    def handle_endtag(self, tag):
        if tag == "script":
            self.in_next = False

    def handle_data(self, data):
        if self.in_next:
            self.next_json.append(data)


def get(url, host, role, requests):
    p = urlsplit(url)
    if (p.scheme != "https" or p.netloc != host or p.fragment or any(ord(c) < 33 or c in '"\\' for c in url)
            or role == "linked-js" and (not p.path.endswith(".js") or p.query)):
        raise Stop("Unexpected resource address.")
    cmd = [shutil.which("curl") or "curl", "--disable", "--silent", "--globoff", "--compressed", "--proto", "=https",
           "--connect-timeout", "5", "--max-time", "15", "--max-filesize", "6291456", "--config", "-",
           "--write-out", "\nCURL:%{http_code}"]
    result = subprocess.run(cmd, input=('url = "' + url + '"\n').encode(), stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=17)
    body, _, status = result.stdout.rpartition(b"\nCURL:")
    code = int(status) if status.isdigit() and len(status) == 3 else 0
    requests.append({"role": role, "http": code})
    if result.returncode or code != 200 or len(body) > 6291456:
        raise Stop(f"{role} HTTP {code} or transport/size limit; stopped.")
    text = body.decode(errors="replace")
    if role != "linked-js" and CAPTCHA.search(text[:65536]):
        raise Stop("Public page returned a challenge; stopped.")
    return text


def flag(value):
    if value is None or isinstance(value, bool) or type(value) is int and 0 <= value <= 99:
        return value
    if isinstance(value, str):
        if not value.strip():
            return "empty"
        if SAFE_FLAG.fullmatch(value.strip()):
            return value.strip().lower()
        if "edef8ba9" in value.lower():
            return "Widevine UUID"
        labels = sorted(set(re.findall(r"widevine|playready|fairplay|clear.?key|sample-aes|aes-128|cenc|cbcs", value.lower())))
        return labels or "other string"
    return {"kind": type(value).__name__, "count": len(value)} if isinstance(value, (dict, list)) else "other"


def title_flags(obj, path, out, depth=0):
    if not isinstance(obj, dict) or depth > 8:
        return
    for key, value in obj.items():
        if not re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]{0,40}", key) or SENSITIVE.search(key):
            continue
        child = (path + "." + key).lstrip(".")
        if CONFIG.fullmatch(key):
            out[child] = flag(value)
        if key not in {"urls", "dmsData", "navdata", "subCategories", "genreData", "watchlistData", "chnData"}:
            title_flags(value, child, out, depth+1)


def abstract(code):
    # Lex the whole source before selecting a window. Only allowlisted words and
    # punctuation survive. Literal names unknown to this audit, long numbers and
    # identifiers (including any credentials) are always replaced.
    tokens = []
    for m in LEX.finditer(code):
        literal, word, number, punct = m.groups()
        if literal:
            name = literal[1:-1]
            token = '"' + name.lower() + '"' if name.lower() in WORDS else '"…"'
        elif word:
            token = word if word.lower() in WORDS else "_"
        elif number:
            token = "#"
        else:
            token = punct
        tokens.append((m.start(), token))
    return tokens


def handlers(code):
    # Restrict to the structural neighborhood of explicit license-handler calls.
    # A neighborhood is evidence for review, not a wire observation.
    import bisect
    found = list(ANCHOR.finditer(code))
    if not found:
        return []
    tokens = abstract(code)
    starts = [t[0] for t in tokens]
    evidence = []
    for match in found[:80]:
        i = bisect.bisect_left(starts, match.start())
        window = [v for _, v in tokens[max(0, i-12):i+100]]
        near = {v.lower().strip('"') for v in window}
        boundary = sorted(near & {"authorization", "cookie", "credentials", "withcredentials", "allowcrosssitecredentials",
                                 "bearer", "headers", "jwt", "ironcookie", "fetch", "setrequestheader", "post"})
        item = {"anchor": match[0].rstrip(" =:("), "nearby": boundary}
        if set(boundary) & {"authorization", "cookie", "credentials", "withcredentials", "allowcrosssitecredentials", "jwt", "ironcookie"}:
            item["structure"] = "".join(window)[:460]
        if item not in evidence:
            evidence.append(item)
    return sorted(evidence, key=lambda row: "structure" not in row)[:10]


def audit(watch, details):
    host = urlsplit(watch).netloc
    result = {"requests": [], "pages": {}, "linkedCode": []}
    try:
        watch_scripts = []
        registry = set()
        for role, url in (("free-watch-page", watch), ("published-detail-page", details)):
            doc = Page()
            doc.feed(get(url, host, role, result["requests"]))
            props = json.loads("".join(doc.next_json))["props"]["pageProps"]
            facts = {}
            for key in ("drmScheme", "itemDetailsData", "initialState", "movieData"):
                if key in props:
                    title_flags({key: props[key]}, "", facts)
            # Inspect ordinary route names only. Never read values of jwt, ironCookie,
            # credentials, authorization or key/secret properties.
            urls = props.get("urls")
            if isinstance(urls, dict):
                registry.update(k for k in urls if isinstance(k, str) and re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]{0,47}", k)
                                and MEDIA.search(k) and not SENSITIVE.search(k))
            result["pages"][role] = {"titleFlags": facts, "hasCredentialPropertyNames":
                                     sorted(k for k in ("jwt", "ironCookie") if k in props)}
            if role == "free-watch-page":
                watch_scripts = [urljoin(watch, s) for s in doc.scripts]
        result["publishedMediaRouteNames"] = sorted(registry)[:32]
        scripts = []
        for u in dict.fromkeys(watch_scripts):
            p = urlsplit(u)
            if p.netloc == host and p.scheme == "https" and not p.query and p.path.endswith(".js") and not re.search(
                r"framework|polyfill|webpack|_buildManifest|_ssgManifest|/main-|/analytics", p.path, re.I
            ):
                scripts.append(u)
        scripts.sort(key=lambda u: (not bool(re.search("watch|player", urlsplit(u).path, re.I)),
                                    "/pages/_app-" not in urlsplit(u).path))
        for u in scripts[:9]:
            code = get(u, host, "linked-js", result["requests"])
            route_refs = [k for k in sorted(registry) if k in code]
            evidence = handlers(code)
            if evidence or route_refs:
                role = "watch page" if re.search(r"watch|player", unquote(urlsplit(u).path), re.I) else "shared code"
                result["linkedCode"].append({"role": role, "mediaRouteReferences": route_refs, "licenseHandlers": evidence})
        result["outcome"] = "Inspected published code. A license response was not sampled."
    except (Stop, ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError) as e:
        result["outcome"] = str(e) if isinstance(e, Stop) else "Transport failure or unexpected page shape."
    return result


if __name__ == "__main__":
    print(json.dumps({brand: audit(*pages) for brand, pages in PAGES.items()}, indent=2))

if __name__ != "__main__":
    import os
    import sys
    import unittest

    @unittest.skipUnless(os.environ.get("GITHUB_REF_NAME") == "spike-cineverse-vod", "Manual Cineverse feasibility branch")
    class CineverseEvidence(unittest.TestCase):
        def test_collect_public_evidence(self):
            result = subprocess.run([sys.executable, __file__], capture_output=True, text=True, check=True)
            for name, report in json.loads(result.stdout).items():
                print("CINEVERSE_EVIDENCE " + name + " " + json.dumps(report, separators=(",", ":")), flush=True)