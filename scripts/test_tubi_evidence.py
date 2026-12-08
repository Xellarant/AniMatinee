# SPDX-License-Identifier: GPL-3.0-or-later
"""Run with python diagnose.py on an ordinary Tubi-supported connection.

Read public Tubi pages and any explicitly published streaming manifest. Emit
only redacted observations about this connection. Requires curl and Python 3.9+.
"""

import base64
import collections
import json
import re
import shutil
import subprocess
import tempfile
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import parse_qsl, urlencode, urljoin, urlsplit, urlunsplit


HOME = "https://tubitv.com/"
FIRST_PARTY = ("tubitv.com", "tubi.tv")
MEDIA_CDNS = ("akamaized.net", "akamaihd.net", "cloudfront.net", "fastly.net")
LINK_KINDS = {
    "film": {"movie", "movies"},
    "episode": {"tv-show", "tv-shows", "episode", "episodes"},
    "series": {"series", "show", "shows"},
    "catalog": {"category", "categories", "browse", "collection", "collections"},
    "search": {"search"},
}
KNOWN_FIELDS = {
    "id", "title", "type", "video_resources", "videoResources", "manifest", "video_url",
    "videoUrl", "seasons", "episodes", "ratings", "description", "drm", "license_url",
}


class Stop(Exception):
    """Only messages authored in this script can be included in the report."""


def destination(url, suffixes):
    if not isinstance(url, str) or re.search(r'[\s"\\\x00-\x1f]', url):
        return False
    try:
        p = urlsplit(url)
        host = p.hostname or ""
        return (p.scheme == "https" and p.port in (443, None) and p.username is None
                and p.password is None and not p.fragment
                and any(host == d or host.endswith("." + d) for d in suffixes))
    except ValueError:
        return False


def get(url, step, media=False):
    allowed = FIRST_PARTY + MEDIA_CDNS if media else FIRST_PARTY
    with tempfile.TemporaryDirectory() as d:
        body = Path(d, "response")
        for _ in range(4):
            if not destination(url, allowed):
                raise Stop("Destination outside the probe's permitted HTTPS origins.")
            if urlsplit(url).hostname == "gdpr.tubi.tv":
                raise Stop("Tubi redirected this connection to its regional availability notice.")
            if not media and re.search(r"/(?:login|signin|sign-in|register)(?:/|$)", urlsplit(url).path, re.I):
                raise Stop("Tubi directed this request to account sign-in.")
            # A published media URL can include credentials in its query. Supply
            # the URL through stdin and discard curl diagnostics. Never use cookies.
            p = subprocess.run(
                [shutil.which("curl.exe") or shutil.which("curl") or "curl", "-q", "-s",
                 "--globoff", "--proto", "=https", "--connect-timeout", "6", "--max-time", "18",
                 "--max-filesize", str(5 * 1024 * 1024), "-o", str(body),
                 "-w", "%{http_code}\n%{redirect_url}", "--config", "-"],
                input=f'url = "{url}"\n'.encode(), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                timeout=22, check=False,
            )
            code, _, redirect = p.stdout.partition(b"\n")
            status = int(code) if re.fullmatch(rb"[0-9]{3}", code) else 0
            step.setdefault("http", []).append(status)
            if p.returncode:
                step["curlExit"] = p.returncode
                raise Stop("Curl transport or response-size limit.")
            if 300 <= status < 400 and redirect:
                url = redirect.decode("utf-8")
                continue
            if status != 200:
                raise Stop("Public request did not return HTTP 200.")
            return url, body.read_bytes()
        raise Stop("Redirect limit.")


class Page(HTMLParser):
    def __init__(self, url):
        super().__init__(convert_charrefs=True)
        self.url = url
        self.links = collections.defaultdict(dict)
        self.fields = set()
        self.media = []
        self.in_script = False
        self.forms = []
        self.form = None

    def candidate(self, value):
        if isinstance(value, str) and re.search(r"\.(?:m3u8|mpd)(?:[?#]|$)", value, re.I):
            u = urljoin(self.url, value)
            if u not in self.media and destination(u, FIRST_PARTY + MEDIA_CDNS):
                self.media.append(u)

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "a" and a.get("href"):
            u = urljoin(self.url, a["href"])
            if destination(u, FIRST_PARTY):
                parts = set(urlsplit(u).path.lower().strip("/").split("/"))
                for kind, patterns in LINK_KINDS.items():
                    if parts & patterns:
                        self.links[kind][u] = None
        elif tag == "script":
            self.in_script = not a.get("src")
        elif tag in ("video", "source"):
            self.candidate(a.get("src"))
        elif tag == "form" and (a.get("method") or "GET").upper() == "GET":
            self.form = {"action": urljoin(self.url, a.get("action") or self.url), "name": None, "other": False}
        elif tag == "input" and self.form is not None and a.get("name"):
            if (a.get("type") or "text").lower() in ("search", "text") and a["name"].lower() in ("q", "query", "search"):
                self.form["name"] = a["name"]
            elif (a.get("type") or "").lower() != "submit":
                self.form["other"] = True

    def handle_endtag(self, tag):
        if tag == "script":
            self.in_script = False
        if tag == "form" and self.form is not None:
            f = self.form
            if f["name"] and not f["other"] and destination(f["action"], FIRST_PARTY):
                s = urlsplit(f["action"])
                query = parse_qsl(s.query) + [(f["name"], "anime")]
                self.forms.append(urlunsplit(s._replace(query=urlencode(query))))
            self.form = None

    def handle_data(self, data):
        if not self.in_script:
            return
        # Only read already published inline structured data. Never execute JS or
        # follow synthesized endpoints inferred from client implementation details.
        data = data.strip()
        prefix = re.match(r"^(?:window\.)?__[A-Za-z0-9_]+\s*=\s*", data)
        try:
            obj, _ = json.JSONDecoder().raw_decode(data[prefix.end():] if prefix else data)
        except (ValueError, RecursionError):
            return
        queue = [(obj, False)]
        while queue:
            obj, media_context = queue.pop()
            if isinstance(obj, dict):
                self.fields.update(KNOWN_FIELDS.intersection(obj))
                for key, value in obj.items():
                    media_field = key in {"video_resources", "videoResources", "manifest", "video_url", "videoUrl", "contentUrl"}
                    queue.append((value, media_context or media_field))
            elif isinstance(obj, list):
                queue.extend((v, media_context) for v in obj)
            elif isinstance(obj, str) and media_context:
                self.candidate(obj)


def visit(url, step):
    final, body = get(url, step)
    data = body.decode("utf-8", "replace")
    if re.search(r"<title[^>]*>\s*(?:just a moment|access denied|captcha)|"
                 r"not currently available in your area|unfortunately,? tubi is (?:not available|unavailable) in your area",
                 data[:300000], re.I):
        raise Stop("Tubi presented a regional unavailability or access-check page.")
    if not re.search(r"<(?:!doctype html|html)(?:\s|>)", data[:4096], re.I):
        raise Stop("Page response was not recognizable HTML.")
    page = Page(final)
    page.feed(data)
    step.update(links={k: len(v) for k, v in sorted(page.links.items())},
                structuredFields=sorted(page.fields), searchForms=len(page.forms),
                linkedManifests=len(page.media))
    return page


def observed_lifetime(url):
    for _, token in parse_qsl(urlsplit(url).query):
        if not re.fullmatch(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]{1,8192}\.[A-Za-z0-9_-]+", token):
            continue
        try:
            payload = token.split(".")[1]
            claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
            start, end = claims["iat"], claims["exp"]
            if type(start) is int and type(end) is int and start < end:
                return end - start
        except (ValueError, TypeError, KeyError, RecursionError):
            pass
    return None


def main():
    report = {"source": "Tubi", "steps": []}
    def step(name):
        row = {"step": name}
        report["steps"].append(row)
        return row

    try:
        home = visit(HOME, step("home"))
        pages = [home]
        titles = []
        for kind in ("catalog", "search", "film", "series", "episode"):
            candidates = [u for p in pages for u in p.links[kind]]
            if kind == "search":
                forms = [u for p in pages for u in p.forms]
                candidates = forms or candidates
            if candidates:
                row = step(kind)
                if kind == "search":
                    row["requested"] = "published GET form" if forms else "published link"
                sample = visit(candidates[0], row)
                pages.append(sample)
                if kind in ("film", "series", "episode"):
                    titles.append(sample)
        urls = [u for p in titles for u in p.media]
        if not urls:
            raise Stop("No explicit anonymous manifest on the sampled content pages; player traffic and expiry remain unverified.")
        row = step("published-manifest")
        final, body = get(urls[0], row, media=True)
        if body.lstrip().startswith(b"#EXTM3U"):
            row["format"] = "HLS"
            row["keyOrSessionKeyTag"] = bool(re.search(rb"^#EXT-X-(?:SESSION-)?KEY:", body, re.M))
        elif re.search(rb"<(?:[\w.-]+:)?MPD[\s>]", body[:16000]):
            row["format"] = "DASH"
            row["contentProtection"] = b"ContentProtection" in body
        else:
            raise Stop("Published URL did not return a recognizable manifest.")
        row["jwtClaimLifetimeSeconds"] = observed_lifetime(final) or observed_lifetime(urls[0])
        report["outcome"] = "Sampled one manifest; playback, refresh and resume remain unverified."
    except Stop as e:
        report["outcome"] = str(e)
    except (OSError, ValueError, subprocess.TimeoutExpired, RecursionError):
        report["outcome"] = "Unexpected transport or document format; raw details withheld."
    print(json.dumps(report, indent=2))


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