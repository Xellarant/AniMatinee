# SPDX-License-Identifier: GPL-3.0-or-later
"""Read known public Tubi pages with curl. Prints only redacted JSON. Python 3.9+."""

import base64
import collections
import json
import re
import shutil
import subprocess
import tempfile
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urljoin, urlsplit


SITE = "https://tubitv.com"
ROUTES = [
    ("home", "/"), ("movies", "/movies"), ("search", "/search/Ghost%20Stories"),
    ("film", "/movies/100039332/ghost-stories"), ("series", "/series/300016333/ghost-stories-dubbed"),
    ("episode", "/tv-shows/200224039/s01-e01-amanojaku-tonight-the-spirits-will-be-resurrected"),
]
FIRST_PARTY = ("tubitv.com", "tubi.tv")
ASSETS = FIRST_PARTY + ("akamaized.net", "akamaihd.net", "cloudfront.net", "fastly.net")
FIELDS = set("id @id @graph @type type title name content contents category categories items data "
             "results seasons episodes video video_resources videoResources manifest url contentUrl "
             "image thumbnailUrl poster duration description drm license_url".split())
HIDDEN_MEDIA = re.compile(r"trailer|promo|teaser|clip|advert|preview|(?:^|[^a-z])ads?(?:$|[^a-z])", re.I)


class Stop(Exception):
    pass


def acceptable(url, domains):
    if not isinstance(url, str) or re.search(r'[\s"\\\x00-\x1f]', url):
        return False
    try:
        p = urlsplit(url)
        return (p.scheme == "https" and p.port in (None, 443) and p.username is None
                and p.password is None and not p.fragment and p.hostname is not None
                and any(p.hostname == d or p.hostname.endswith("." + d) for d in domains))
    except ValueError:
        return False


def gate(status, headers, body):
    # Check explicit gate signals even on a 200 response. Do not load challenge scripts.
    if re.search(rb"(?im)^x-amzn-waf-action\s*:\s*(?:challenge|captcha)\b", headers):
        return "AWS WAF action header"
    if re.search(rb"(?i)awswaf(?:integration|\.com)|window\.gokuProps|\.waf\.aws\.amazon\.com/", body):
        return "AWS WAF integration or challenge"
    if re.search(rb"(?im)^cf-mitigated:\s*challenge", headers) or re.search(rb"(?i)challenge-platform/|cf-chl-|<title>just a moment", body):
        return "Cloudflare challenge"
    if re.search(rb"(?i)captcha-delivery\.com/(?:captcha|interstitial)|/_Incapsula_Resource|px-captcha|geo\.captcha-delivery\.com", body):
        return "Automated-access check"
    if re.search(rb"(?i)enable javascript and cookies to continue|checking your browser before accessing|"
                 rb"<title[^>]*>\s*(?:human verification|pardon our interruption|attention required)", body):
        return "Browser verification"
    if re.search(rb"(?i)not (?:currently )?available in (?:your|this) (?:area|region|country)|unavailable in your (?:area|region|country)", body):
        return "Regional availability notice"
    if re.search(rb"(?is)<title[^>]*>\s*(?:access denied|unauthori[sz]ed|captcha|security check|verify you are human)", body):
        return "Access check"
    if re.search(rb"(?is)<title[^>]*>\s*(?:sign[ -]?in|log[ -]?in|create an account)|(?:must|need to) (?:sign|log) in to (?:watch|continue)", body):
        return "Account required"
    if status in (401, 403, 429, 451):
        return f"HTTP {status} access restriction"
    return None


def get(url, row, asset=False):
    domains = ASSETS if asset else FIRST_PARTY
    with tempfile.TemporaryDirectory() as d:
        body_path, headers_path = Path(d, "body"), Path(d, "headers")
        for _ in range(4):
            if not acceptable(url, domains):
                raise Stop("URL outside the inspected HTTPS origins.")
            u = urlsplit(url)
            if u.hostname == "gdpr.tubi.tv" or re.search(r"/(?:sign[-_]?in|log[-_]?in|register)(?:/|$)", u.path, re.I):
                raise Stop("Service directed the request to regional availability or sign-in.")
            result = subprocess.run(
                [shutil.which("curl.exe") or shutil.which("curl") or "curl", "-q", "-s", "--globoff", "--proto", "=https",
                 "--connect-timeout", "5", "--max-time", "20", "--max-filesize", "6291456",
                 "-D", str(headers_path), "-o", str(body_path), "-w", "%{http_code}\n%{redirect_url}", "--config", "-"],
                input=f'url = "{url}"\n'.encode(), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=24,
            )
            code, _, loc = result.stdout.partition(b"\n")
            status = int(code) if re.fullmatch(rb"\d{3}", code) else 0
            row.setdefault("http", []).append(status)
            if result.returncode:
                row["curlExit"] = result.returncode
                raise Stop("Curl transport or response-size limit.")
            data, headers = body_path.read_bytes(), headers_path.read_bytes()
            reason = gate(status, headers, data[:500000])
            if reason:
                row.update(gate=reason, pageClass="access gate")
                title = re.search(rb"(?is)<title[^>]*>([^<]{0,180})</title>", data[:100000])
                row["titleClass"] = safe_title(title[1].decode("utf-8", "replace") if title else "")
                row["enableJavaScriptText"] = bool(re.search(rb"(?i)enable javascript|javascript (?:is )?required", data[:500000]))
                raise Stop(reason)
            if 300 <= status < 400 and loc:
                url = loc.decode()
                continue
            if status != 200:
                raise Stop(f"Public request returned HTTP {status}.")
            return url, data
        raise Stop("Redirect limit.")


class Page(HTMLParser):
    def __init__(self, route):
        super().__init__(convert_charrefs=True)
        self.title_id = route.split("/")[2] if re.match(r"^/(movies|series|tv-shows)/[0-9]+/", route) else None
        self.counts = collections.Counter()
        self.paths = set()
        self.manifests = []
        self.art = None
        self.in_title = False
        self.title = ""
        self.inline = False

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "title":
            self.in_title = True
        elif tag == "script":
            self.inline = not a.get("src")
            self.counts["inlineScripts" if self.inline else "script[src]"] += 1
        elif tag == "meta" and a.get("property") == "og:image" and a.get("content"):
            self.art = self.art or a["content"]
            self.counts['meta[property="og:image"]'] += 1
        elif tag == "a" and a.get("href"):
            self.counts["a[href]"] += 1
            m = re.match(r"^(?:https://tubitv\.com)?/(movies|tv-shows|series)/[0-9]+/", a["href"])
            if m:
                self.counts["a[href]:" + m[1]] += 1
        elif tag == "noscript" or (tag == "div" and a.get("id") in ("app", "root", "__next")):
            self.counts["noscript" if tag == "noscript" else "appRoot"] += 1

    def handle_endtag(self, tag):
        if tag == "script":
            self.inline = False
        if tag == "title":
            self.in_title = False

    def handle_data(self, data):
        if self.in_title:
            self.title += data[:160]
        if not self.inline:
            return
        data = data.strip()
        assignment = re.match(r"^(?:window\.)?__[A-Za-z0-9_]+\s*=\s*", data)
        try:
            obj, _ = json.JSONDecoder().raw_decode(data[assignment.end():] if assignment else data)
        except (ValueError, RecursionError):
            return
        self.counts["inlineJsonValues"] += 1
        self.visit_json(obj)

    def visit_json(self, root):
        queue = [(root, "$", False, False, False)]
        while queue:
            obj, path, matched, resource, promo = queue.pop()
            if isinstance(obj, dict):
                if self.title_id and "id" in obj:
                    matched = str(obj["id"]) == self.title_id
                    resource = False
                promo = promo or any(HIDDEN_MEDIA.search(str(obj.get(k, ""))[:250]) for k in ("type", "@type", "name", "title"))
                for key, value in obj.items():
                    child = path + "." + (key if key in FIELDS else "*")
                    if key in FIELDS and len(child) <= 120 and len(self.paths) < 64:
                        self.paths.add(child)
                    is_resource = resource or key in ("video_resources", "videoResources")
                    is_promo = promo or bool(HIDDEN_MEDIA.search(key))
                    if (matched and is_resource and not is_promo and key in ("url", "manifest", "contentUrl")
                            and isinstance(value, str) and re.search(r"\.(?:m3u8|mpd)(?:\?|$)", value, re.I)
                            and not HIDDEN_MEDIA.search(urlsplit(value).path)):
                        self.manifests.append(value)
                    if isinstance(value, (list, dict)):
                        queue.append((value, child, matched, is_resource, is_promo))
            elif isinstance(obj, list):
                queue.extend((value, path + "[]", matched, resource, promo) for value in obj if isinstance(value, (list, dict)))


def safe_title(title):
    labels = (("ghost stories", "sample title"), ("tubi", "Tubi"), ("verification", "verification"),
              ("security", "security"), ("access denied", "access denied"), ("just a moment", "challenge"))
    return next((label for text, label in labels if text in title.lower()), "other" if title.strip() else "absent")


def lifetime(url):
    for match in re.finditer(r"(?<![\w.-])([\w-]+)\.([\w-]{1,8192})\.([\w-]+)(?![\w.-])", unquote(url)):
        try:
            data = json.loads(base64.urlsafe_b64decode(match[2] + "=" * (-len(match[2]) % 4)))
            start, end = data.get("iat"), data.get("exp")
            if type(start) is int and type(end) is int and start < end:
                return end - start
        except (AttributeError, ValueError, RecursionError):
            pass
    return None


def main():
    report = {"source": "Tubi", "steps": []}
    def step(label):
        row = {"step": label}
        report["steps"].append(row)
        return row
    arts, manifests = [], []
    try:
        for label, route in ROUTES:
            row = step(label)
            final, data = get(SITE + route, row)
            if not re.search(rb"(?i)<(?:!doctype html|html)(?:\s|>)", data[:4096]):
                raise Stop("Expected a public HTML page.")
            page = Page(route)
            page.feed(data.decode("utf-8", "replace"))
            row["titleClass"] = safe_title(page.title)
            row["enableJavaScriptText"] = bool(re.search(rb"enable (?:or allow )?javascript|javascript (?:is )?required", data, re.I))
            row["selectors"] = dict(page.counts)
            row["publishedFieldPaths"] = sorted(page.paths)
            row["pageClass"] = ("structured page" if page.counts["inlineJsonValues"] else "linked HTML"
                                if page.counts["a[href]"] else "script shell" if page.counts["script[src]"] else "unclassified HTML")
            row["matchingFullTitleManifestCount"] = len(page.manifests)
            if page.title_id and page.art:
                arts.append(urljoin(final, page.art))
            manifests.extend(urljoin(final, m) for m in page.manifests)
        for label, urls in (("sample-title-artwork", arts), ("sample-title-manifest", manifests)):
            if not urls:
                continue
            row = step(label)
            url = next((u for u in urls if acceptable(u, ASSETS)), None)
            if not url:
                row["outcome"] = "Asset linked on another origin; unverified."
                continue
            final, data = get(url, row, asset=True)
            if label.endswith("artwork"):
                row["format"] = ("JPEG" if data.startswith(b"\xff\xd8\xff") else "PNG" if data.startswith(b"\x89PNG\r\n\x1a\n")
                                 else "WebP" if data[:4] == b"RIFF" and data[8:12] == b"WEBP" else "unrecognized")
            else:
                row["format"] = ("HLS" if data.lstrip().startswith(b"#EXTM3U") else "DASH" if re.search(rb"<(?:[\w.-]+:)?MPD[\s>]", data[:16000]) else "unrecognized")
                if row["format"] in ("HLS", "DASH"):
                    row["keyOrProtectionMarker"] = bool(re.search(rb"^#EXT-X-(?:SESSION-)?KEY:|ContentProtection", data, re.M))
                    row["jwtClaimLifetimeSeconds"] = lifetime(final) or lifetime(url)
        report["outcome"] = "Sampled published pages; playback and session renewal remain unverified."
    except Stop as exc:
        report["outcome"] = str(exc)
    except (ValueError, OSError, subprocess.TimeoutExpired, RecursionError):
        report["outcome"] = "Unexpected document or transport format; raw details withheld."
    print(json.dumps(report))


if __name__ == "__main__":
    main()

if __name__ != "__main__":
    import os
    import unittest
    import sys

    @unittest.skipUnless(os.environ.get("GITHUB_REF_NAME") == "spike-tubi-vod", "Manual Tubi feasibility branch")
    class TubiEvidence(unittest.TestCase):
        def test_collect_public_evidence(self):
            result = subprocess.run([sys.executable, __file__], capture_output=True, text=True, check=True)
            print("TUBI_EVIDENCE " + json.dumps(json.loads(result.stdout), separators=(",", ":")), flush=True)