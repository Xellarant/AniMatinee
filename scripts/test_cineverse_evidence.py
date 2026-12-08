# SPDX-License-Identifier: GPL-3.0-or-later
"""Python 3.9+, curl. Run: python -B build/diagnostics/cineverse/diagnose.py

Public references: https://www.cineverse.com/channels/ links both homepages.
https://explore.retrocrush.tv/ links Movies and Shows, and
https://explore.retrocrush.tv/anime101/ links the Astro Boy details page.
The Midnight Pulp film URL is the published first-party Blood and High Heels page.
Only follow literal public resource links. Never invoke JS, license endpoints, or media segments.
"""
import json
import re
import shutil
import subprocess
import sys
from html.parser import HTMLParser
from urllib.parse import urljoin, urlsplit
from xml.etree import ElementTree


SEEDS = {
    "RetroCrush": ["https://www.retrocrush.tv/", "https://www.retrocrush.tv/movies",
                   "https://www.retrocrush.tv/shows", "https://www.retrocrush.tv/details/DMR00001413/Astro-Boy-(1963)"],
    "Midnight Pulp": ["https://www.midnightpulp.com/", "https://www.midnightpulp.com/?movie=blood-and-high-heels"],
}
BRANDS = ("retrocrush.tv", "midnightpulp.com", "cineverse.com", "cinedigm.com")
CDNS = ("cloudfront.net", "akamaized.net", "akamaihd.net", "akamai.net", "fastly.net")
PUBLIC_ROUTE_WORDS = set("api v catalog catalogue catalogs categories category collections collection playlist "
                         "playlists discover browse episodes episode movies movie series metadata contents content "
                         "asset assets search vod home show shows config configurations configuration json public "
                         "details detail genres seasons season films film list get page pages latest featured all "
                         "recommendations recs popular data web videos video rails rail tabs channels channel".split())
CONTENT = re.compile(r"catalog|categories|collection|playlist|discover|browse|episode|movie|series|metadata|"
                     r"contents?|assets?|search|vod|home|movie|shows?|config", re.I)
PRIVATE = re.compile(r"license|licence|auth|session|entitlement|payment|subscribe|purchase|logout|login|sign.?in|"
                     r"account|captcha|challenge|admin|token|profile|register|metrics|track|beacon|analytics", re.I)
WIDEVINE = re.compile(r"edef8ba9[-]?79d6[-]?4ace[-]?a3c8[-]?27dcd51d21ed|com\.widevine", re.I)
GATE = re.compile(r"<title[^>]*>\s*(?:Just a moment|Access Denied|Attention Required|"
                  r"Verify (?:you|your)|Request blocked)|/cdn-cgi/challenge-platform/|"
                  r"access to this (?:website|service) is restricted|not available in your (?:country|region)", re.I)
LINK = re.compile(r"""["']((?:https://|/)[^"'\s\\<>`]{2,250})["']""")
FIELD = re.compile(r"title|name|description|poster|image|thumb|artwork|hero|backdrop|cover|tile|landscape|"
                   r"season|episode|film|movie|series|stream|manifest|hls|dash|drm|license|protection|widevine|"
                   r"playable|premium|access|subscription|price|offer|entitlement|^id$|^@type$", re.I)


class Stop(Exception):
    pass


def public(url):
    try:
        p = urlsplit(url)
        host = p.hostname or ""
        if (p.scheme == "https" and not p.username and not p.password and p.port in (None, 443)
                and re.fullmatch(r"(?:[a-z0-9-]+\.)+[a-z]{2,63}", host) and not p.fragment
                and not host.endswith((".local", ".internal", ".localhost", ".home", ".lan"))
                and not any(ord(c) < 33 or c in '"\\' for c in url)):
            return host
    except (TypeError, ValueError):
        pass
    return ""


def under(url, domains):
    host = public(url)
    return any(host == d or host.endswith("." + d) for d in domains)


def media_host(url):
    host = public(url)
    return under(url, BRANDS + CDNS) or bool(re.fullmatch(
        r"(?:[a-z0-9.-]+\.)?s3(?:[.-][a-z]{2}(?:-[a-z0-9]+)+)?\.amazonaws\.com", host))


def public_route(path):
    def segment(word):
        if re.fullmatch(r"v[0-9]{1,2}", word, re.I):
            return word
        parts = re.split(r"[-_.]", word)
        return word if all(p.lower() in PUBLIC_ROUTE_WORDS for p in parts) else "{value}"
    return "/" + "/".join(segment(s) for s in path.strip("/").split("/") if s)


def label(url):
    p = urlsplit(url)
    path = re.sub(r"[A-Za-z0-9_=%.-]{40,}", "{value}", p.path)
    return public(url) + path[:180]


def get(url):
    if not public(url):
        raise Stop("Invalid HTTPS resource; stopped.")
    # Do not follow redirects, carry cookies, send authorization, or render challenge pages.
    args = [shutil.which("curl") or shutil.which("curl.exe") or "curl", "--disable", "--silent",
            "--compressed", "--globoff", "--proto", "=https", "--connect-timeout", "6", "--max-time", "16",
            "--max-filesize", "8388608", "--config", "-", "--write-out", "\nCINEVERSE:%{http_code} %{content_type}"]
    try:
        run = subprocess.run(args, input=('url = "' + url + '"\n').encode(), stdout=subprocess.PIPE,
                             stderr=subprocess.DEVNULL, timeout=18)
    except (OSError, subprocess.TimeoutExpired):
        raise Stop("Curl transport failed before a usable HTTP response.") from None
    body, sep, trailer = run.stdout.rpartition(b"\nCINEVERSE:")
    match = re.fullmatch(rb"(\d{3}) ([^\r\n]*)", trailer)
    if run.returncode or not sep or not match or len(body) > 8388608:
        raise Stop("Curl timeout, transport failure or size limit.")
    mime = match[2].split(b";", 1)[0].decode("ascii", errors="ignore").lower()
    return int(match[1]), mime if re.fullmatch(r"[a-z0-9./+-]+", mime) else "", body


class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.scripts, self.data, self.code, self.media, self.catalog, self.pages, self.art = [], [], [], [], [], [], []
        self.inline = None

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "script":
            self.inline = None
            if a.get("src"):
                self.scripts.append(a["src"])
            elif "json" in (a.get("type") or ""):
                self.inline = self.data
            elif (a.get("type") or "") in ("", "text/javascript", "module", "application/javascript"):
                self.inline = self.code
        if tag in ("source", "video") and a.get("src"):
            self.media.append(a["src"])
        if tag == "link" and a.get("href") and (a.get("as") == "fetch" or a.get("type") == "application/json"):
            self.catalog.append(a["href"])
        if tag == "a" and a.get("href"):
            self.pages.append(a["href"])
        if tag == "meta" and a.get("property") in ("og:image", "twitter:image") and a.get("content"):
            self.art.append(a["content"])

    def handle_endtag(self, tag):
        if tag == "script":
            self.inline = None

    def handle_data(self, data):
        if self.inline is not None:
            self.inline.append(data)


def is_manifest(url):
    return bool(public(url)) and urlsplit(url).path.lower().endswith((".m3u8", ".mpd"))


def schema(data):
    fields, manifests, image_hosts = set(), [], set()

    def walk(obj, path="", depth=0):
        if depth > 10:
            return
        if isinstance(obj, dict):
            for key, value in obj.items():
                if not isinstance(key, str) or not re.fullmatch(r"[@\w-]{1,48}", key):
                    continue
                child = (path + "." + key).lstrip(".")
                if FIELD.search(key):
                    fields.add(child)
                if isinstance(value, str):
                    if is_manifest(value) and not PRIVATE.search(key) and not re.search(r"trailer|preview|advert", child, re.I):
                        manifests.append(value)
                    if re.search(r"(poster|image|thumb|artwork|backdrop|cover|tile)", child, re.I) and public(value):
                        image_hosts.add(public(value))
                elif isinstance(value, (dict, list)):
                    walk(value, child, depth+1)
        elif isinstance(obj, list):
            for value in obj[:6]:
                walk(value, path + "[]", depth+1)

    walk(data)
    return {"fields": sorted(fields)[:120], "artworkHosts": sorted(image_hosts)[:10]}, manifests


def bundle(text, base):
    # Public literal paths are leads only. Never combine URL fragments, infer request
    # parameters, extract providers' keys, or issue GETs to these code strings.
    hints = set()
    for literal in LINK.findall(text):
        url = urljoin(base, literal)
        p = urlsplit(url)
        if ((literal.startswith("/") and not literal.startswith("//") or under(url, BRANDS))
                and CONTENT.search(p.path) and not PRIVATE.search(p.path) and not p.query
                and not re.search(r"\.(?:js|svg|css|png|jpe?g|webp|woff2?)$", p.path, re.I)
                and not any(x in p.path for x in ("{", "}", "$"))):
            # A bundle's origin need not be the API origin. Keep relative routes
            # relative and expose only a fixed catalogue vocabulary, never dynamic values.
            hints.add(("" if literal.startswith("/") else public(url)) + public_route(p.path))
    config = set()
    for match in re.finditer(r"""(?:api(?:Base)?(?:URL|Host|Domain)|baseURL|contentAPI)["']?\s*[:=]\s*["'](https://[^"'\s]+)""", text, re.I):
        host = public(match[1])
        if host and not any(len(part) >= 32 for part in host.split(".")):
            config.add(host)
    return {"publicRouteLiterals": sorted(hints)[:35], "declaredApiHosts": sorted(config)[:20],
            "playerCodeMentionsWidevine": bool(WIDEVINE.search(text))}


def manifest_kind(body):
    s = body.decode("utf-8-sig", errors="replace").strip()
    if s.startswith("#EXTM3U"):
        lines = [line.strip() for line in s.splitlines() if line.strip()]
        keys = [line for line in lines if line.startswith(("#EXT-X-KEY:", "#EXT-X-SESSION-KEY:"))]
        methods = {m[1] for line in keys for m in [re.search(r"(?:[:,])METHOD=([A-Z0-9-]+)", line)] if m}
        drm = any(WIDEVINE.search(line) for line in keys)
        others = any('KEYFORMAT="' in line and 'KEYFORMAT="identity"' not in line for line in keys)
        master = any(line.startswith("#EXT-X-STREAM-INF:") for line in lines)
        child = next((lines[i+1] for i, line in enumerate(lines[:-1]) if line.startswith("#EXT-X-STREAM-INF:")
                      and not lines[i+1].startswith("#")), None)
        media = any(line.startswith("#EXTINF:") for line in lines)
        return {"format": "HLS", "level": "master" if master else "media" if media else "unknown",
                "keyMethods": sorted(methods), "widevine": drm, "otherKeyFormat": others}, child
    try:
        root = ElementTree.fromstring(s)
        if root.tag.split("}")[-1] == "MPD":
            ids = [e.get("schemeIdUri", "") for e in root.iter() if e.tag.split("}")[-1] == "ContentProtection"]
            return {"format": "DASH", "widevine": any(WIDEVINE.search(i) for i in ids),
                    "protectionDeclared": bool(ids)}, None
    except ElementTree.ParseError:
        pass
    return {"format": "unrecognized"}, None


def inspect(name, seeds):
    report = {"requests": [], "pages": [], "bundles": [], "catalogData": [], "manifests": []}
    seen = set()

    def request(url, role):
        if url in seen or len(seen) >= 20:
            return None
        seen.add(url)
        entry = {"role": role, "resource": public(url) if role == "explicit-playlist" else label(url)}
        report["requests"].append(entry)
        status, mime, body = get(url)
        entry.update(http=status, contentType=mime, bytes=len(body))
        if status in (401, 403, 407, 429, 451) or (mime == "text/html" and GATE.search(body[:65536].decode(errors="replace"))):
            raise Stop("An access, location, rate-limit, or browser challenge gate was returned; stopped.")
        if 300 <= status < 400:
            entry["redirectNotFollowed"] = True
        return body if status == 200 else None

    pages, scripts, catalogs, media = list(seeds), [], [], []
    try:
        for page_url in pages:
            body = request(page_url, "public-page")
            if not body:
                continue
            page = Page()
            page.feed(body.decode("utf-8", errors="replace"))
            item = {"resource": label(page_url), "embeddedJson": len(page.data),
                    "linkedScripts": len(page.scripts), "scriptHosts": sorted({public(urljoin(page_url, x)) for x in page.scripts if public(urljoin(page_url, x))}),
                    "pageArtworkHosts": sorted({public(urljoin(page_url, x)) for x in page.art if public(urljoin(page_url, x))})}
            report["pages"].append(item)
            for raw in page.data:
                try:
                    view, links = schema(json.loads(raw))
                except (ValueError, RecursionError):
                    continue
                report["catalogData"].append({"source": "embedded JSON on " + label(page_url), **view})
                media.extend(links)
            for raw in page.code:
                info = bundle(raw, page_url)
                if info["publicRouteLiterals"] or info["declaredApiHosts"]:
                    report["bundles"].append({"source": "inline on " + label(page_url), **info})
            scripts.extend(urljoin(page_url, x) for x in page.scripts)
            catalogs.extend(urljoin(page_url, x) for x in page.catalog)
            media.extend(urljoin(page_url, x) for x in page.media)
            for link in page.pages:
                url = urljoin(page_url, link)
                if (len(pages) < len(seeds)+2 and public(url) == public(page_url) and url not in pages
                        and re.search(r"/(?:movies|shows|details)(?:/|$)", urlsplit(url).path, re.I) and not urlsplit(url).query):
                    pages.append(url)
        for url in dict.fromkeys(catalogs):
            if under(url, BRANDS) and CONTENT.search(urlsplit(url).path) and not PRIVATE.search(urlsplit(url).path):
                body = request(url, "page-linked-data")
                if body:
                    try:
                        view, links = schema(json.loads(body))
                    except (ValueError, RecursionError):
                        continue
                    report["catalogData"].append({"source": label(url), **view})
                    media.extend(links)
        candidates = [u for u in dict.fromkeys(scripts) if media_host(u)
                      and urlsplit(u).path.lower().endswith((".js", ".mjs"))
                      and not PRIVATE.search(urlsplit(u).path)]
        candidates.sort(key=lambda u: (not bool(re.search(r"main|app|config|index", urlsplit(u).path, re.I)),
                                       bool(re.search(r"vendor|polyfill", urlsplit(u).path, re.I))))
        for url in candidates[:5]:
            body = request(url, "page-linked-script")
            if body:
                report["bundles"].append({"source": label(url), **bundle(body.decode(errors="replace"), url)})
        for url in [u for u in dict.fromkeys(media) if is_manifest(u) and media_host(u) and not PRIVATE.search(urlsplit(u).path)][:1]:
            for _ in range(2):
                body = request(url, "explicit-playlist")
                if not body:
                    break
                info, child = manifest_kind(body)
                report["manifests"].append(info)
                if not child or info.get("widevine") or info.get("otherKeyFormat"):
                    break
                url = urljoin(url, child)
                if not is_manifest(url) or not media_host(url) or PRIVATE.search(urlsplit(url).path):
                    break
        report["outcome"] = ("Playlist sampled. No license, key, or segment requested." if report["manifests"]
                             else "No explicit anonymous manifest verified; DRM unknown.")
    except (Stop, ValueError, RecursionError) as e:
        report["outcome"] = str(e) if isinstance(e, Stop) else "Unexpected page shape; stopped."
    return report


WATCH = {
    "RetroCrush": "https://www.retrocrush.tv/watch/DMR00001415/The-Birth-of-Astro-Boy?vod_type=",
    "Midnight Pulp": "https://www.midnightpulp.com/watch/TFD00001092/Santa-Claus-Conquers-the-Martians?vod_type=",
}
TITLE_FIELD = re.compile(r"stream|playback|contenturl|video_?url|media_?url|manifest|hls|dash|drm|"
                         r"widevine|fairplay|playready|encrypt|license|licence|^free$|^avod$|vod_type|is_?premium", re.I)
FLAG = re.compile(r"(?:true|false|yes|no|y|n|on|off|0|1|none|clear|encrypted|free|avod|svod|"
                  r"hls|dash|widevine|fairplay|playready|aes-128|sample-aes)", re.I)


def watch_evidence(page_url):
    # These two titles were played signed out using the publisher's own Watch button.
    report = {"requests": [], "titleFields": {}, "mediaSamples": []}
    urls = []
    def read(url, role):
        status, mime, data = get(url)
        report["requests"].append({"role": role, "host": public(url), "http": status, "mime": mime})
        if status != 200:
            raise Stop(f"{role} returned HTTP {status}; stopped.")
        if mime == "text/html" and GATE.search(data[:65536].decode(errors="replace")):
            raise Stop("Site returned an access gate.")
        return data

    def walk(value, path, depth=0):
        if depth > 16:
            return
        if isinstance(value, dict):
            for key, child in value.items():
                if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]{0,55}", key):
                    continue
                # Exclude global client configuration and unrelated catalogue rows.
                if key in {"urls", "dmsData", "genreData", "watchlistData", "chnData", "navdata",
                           "cast_details", "subCategories", "relatedMovies", "recommendations"}:
                    continue
                where = (path + "." + key).strip(".")
                if TITLE_FIELD.search(key):
                    facts = {"type": type(child).__name__}
                    if isinstance(child, bool) or child is None or (type(child) is int and child in (0, 1)):
                        facts["value"] = child
                    elif isinstance(child, str):
                        if FLAG.fullmatch(child.strip()):
                            facts["value"] = child.strip().lower()
                        elif not child.strip():
                            facts["empty"] = True
                        elif public(child):
                            facts["host"] = public(child)
                        else:
                            facts["mentions"] = sorted(set(re.findall(r"widevine|fairplay|playready|sample-aes|aes-128", child.lower())))
                    elif isinstance(child, (list, dict)):
                        facts["count"] = len(child)
                    if len(report["titleFields"]) < 65:
                        report["titleFields"].setdefault(where, facts)
                if isinstance(child, str) and is_manifest(child) and not PRIVATE.search(key) and not re.search(r"trailer|preview|advert|test", where, re.I):
                    urls.append(child)
                else:
                    walk(child, where, depth+1)
        elif isinstance(value, list):
            for child in value[:5]:
                walk(child, path + "[]", depth+1)

    try:
        page = Page()
        page.feed(read(page_url, "published-watch-page").decode(errors="replace"))
        for raw in page.data:
            try:
                doc = json.loads(raw)
            except ValueError:
                continue
            if isinstance(doc, dict):
                props = doc.get("props", {}).get("pageProps")
                if isinstance(props, dict):
                    report["pagePropsKeys"] = sorted(k for k in props if re.fullmatch(r"[a-zA-Z][a-zA-Z_]{0,42}", k)
                                                     and not PRIVATE.search(k))[:60]
                    walk(props, "")
                elif doc.get("@type") == "VideoObject":
                    walk(doc, "VideoObject")
        urls.extend(urljoin(page_url, u) for u in page.media if is_manifest(urljoin(page_url, u)))
        report["candidateManifestHosts"] = sorted({public(u) for u in urls})
        # cdn.matchpoint.tv was independently returned by both public VOD catalogues in run 29.
        def approved(url):
            return media_host(url) or public(url) == "cdn.matchpoint.tv"
        sampled_types = set()
        for u in dict.fromkeys(urls):
            kind = urlsplit(u).path.lower().rsplit(".", 1)[-1]
            if kind in sampled_types or not approved(u) or PRIVATE.search(urlsplit(u).path):
                continue
            sampled_types.add(kind)
            for _ in range(2):
                data = read(u, "published-manifest")
                info, child = manifest_kind(data)
                report["mediaSamples"].append(info)
                if not child or info.get("widevine") or info.get("otherKeyFormat"):
                    break
                u = urljoin(u, child)
                if not is_manifest(u) or not approved(u) or PRIVATE.search(urlsplit(u).path):
                    break
        report["outcome"] = "Manifest sampled." if report["mediaSamples"] else "No approved literal title manifest observed."
    except Stop as error:
        report["outcome"] = str(error)
    except (TypeError, ValueError, RecursionError, AttributeError):
        report["outcome"] = "Unexpected public watch page structure."
    return report


if __name__ == "__main__":
    if "--watch" in sys.argv[1:]:
        print(json.dumps({name: watch_evidence(url) for name, url in WATCH.items()}, indent=2))
    else:
        print(json.dumps({name: inspect(name, seeds) for name, seeds in SEEDS.items()}, indent=2))

if __name__ != "__main__":
    import os
    import sys
    import unittest

    @unittest.skipUnless(os.environ.get("GITHUB_REF_NAME") == "spike-cineverse-vod", "Manual Cineverse feasibility branch")
    class CineverseEvidence(unittest.TestCase):
        def test_collect_public_evidence(self):
            result = subprocess.run([sys.executable, __file__, "--watch"], capture_output=True, text=True, check=True)
            for name, report in json.loads(result.stdout).items():
                print("CINEVERSE_EVIDENCE " + name + " " + json.dumps(report, separators=(",", ":")), flush=True)