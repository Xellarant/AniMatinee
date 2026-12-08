# SPDX-License-Identifier: GPL-3.0-or-later
"""Public guest playback evidence only. Run with Python 3.9+, curl and Node 20+.

Source for canonical title GET and typed embedded resource mapping:
https://github.com/yt-dlp/yt-dlp/blob/65bef5dc8cfe1776c4d79da35e439dbdbb13a708/yt_dlp/extractor/tubitv.py
Every other request must come directly from the title metadata or its manifest.
"""
import base64
import ipaddress
import json
import re
import shutil
import socket
import subprocess
import tempfile
import time
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urljoin, urlsplit
from urllib.request import getproxies


SITE = "https://tubitv.com"
SAMPLES = [("film", "movies", "100039332", "ghost-stories"), ("episode", "tv-shows", "200224039",
            "s01-e01-amanojaku-tonight-the-spirits-will-be-resurrected")]
FIRST_PARTY = ("tubitv.com", "tubi.tv")
DNS_NAME = re.compile(r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}")
PROMO = re.compile(r"trailer|preview|advertis|teaser|promo", re.I)
DRM = re.compile(r"widevine|playready|fairplay|sample-aes|urn:uuid", re.I)
AD = re.compile(r"(?mi)^#EXT-X-(?:CUE-(?:IN|OUT)|SCTE35)|^#EXT-X-DATERANGE:.*(?:SCTE35|interstitial|CLASS=\"[^\"]*advert)")
ASSIGNMENT = re.compile(r"(?:^|[;\s])window\.__data\s*=\s*")


class Stop(Exception):
    pass


def origin(url):
    if not isinstance(url, str) or re.search(r'[\s"\\\x00-\x1f]', url):
        return None
    try:
        p = urlsplit(url)
        if (p.scheme == "https" and p.port in (None, 443) and p.username is None and not p.fragment
                and DNS_NAME.fullmatch(p.hostname or "")):
            return p.hostname
    except ValueError:
        pass
    return None


def first_party(host):
    return any(host == d or (host or "").endswith("." + d) for d in FIRST_PARTY)


def pin(host):
    # Validate every resolution answer, then make curl use these exact addresses
    # for both the TLS and HTTP connection. A proxy would resolve the name anew.
    try:
        results = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
        ips = sorted({ipaddress.ip_address(r[4][0]) for r in results}, key=lambda x: (x.version, int(x)))
    except (OSError, ValueError):
        raise Stop("Asset or page host did not resolve.") from None
    if not ips or any(not ip.is_global or ip.is_multicast or ip.is_reserved or
                      (ip.version == 6 and (ip.ipv4_mapped or ip.sixtofour or ip.teredo)) for ip in ips):
        raise Stop("Non-public DNS response.")
    addresses = ",".join(str(ip) if ip.version == 4 else f"[{ip}]" for ip in ips)
    return f"{host}:443:{addresses}"


def kind(url):
    path = urlsplit(url).path.lower()
    if re.search(r"\.m3u8$", path): return "HLS"
    if re.search(r"\.mpd$", path): return "DASH"
    if re.search(r"\.(mp4|webm)$", path): return "single media file"
    if first_party(origin(url)) and re.match(r"/(?:[a-z-]+/)?(?:movies|tv-shows|series)/", path):
        return "Tubi title page"
    return "unclassified link"


def get(url, row, purpose):
    if any(getproxies().get(scheme) for scheme in ("https", "all")):
        raise Stop("This runner uses a proxy; direct CDN address validation is unavailable.")
    with tempfile.TemporaryDirectory() as folder:
        body, headers = Path(folder, "body"), Path(folder, "headers")
        for _ in range(4):
            host = origin(url)
            if not host or (purpose == "page" and not first_party(host)):
                raise Stop("Unverified HTTPS destination.")
            if urlsplit(url).hostname == "gdpr.tubi.tv":
                raise Stop("Regional availability notice.")
            row["origin"] = host
            limit = {"page":6291456, "playlist":2097152, "segment":512}[purpose]
            command = [shutil.which("curl.exe") or shutil.which("curl") or "curl", "-q", "-s", "--globoff", "--proto", "=https",
                       "--resolve", pin(host),
                       "--connect-timeout", "5", "--max-time", "20", "--max-filesize", str(limit),
                       "-D", str(headers), "-o", str(body), "-w", "%{http_code}\n%{redirect_url}"]
            if purpose == "segment":
                command.extend(["--range", "0-511"])
            p = subprocess.run(command + ["--config", "-"], input=f'url = "{url}"\n'.encode(),
                               stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=25)
            code, _, loc = p.stdout.partition(b"\n")
            status = int(code) if re.fullmatch(rb"\d{3}", code) else 0
            row.setdefault("http", []).append(status)
            if status in (401, 403):
                raise Stop(f"HTTP {status}; anonymous access rejected.")
            if p.returncode:
                row["curlExit"] = p.returncode
                raise Stop("Curl transport or response-size limit.")
            h, data = headers.read_bytes(), body.read_bytes()
            if (re.search(rb"(?im)^x-amzn-waf-action:\s*(?:captcha|challenge)|^cf-mitigated:\s*challenge", h)
                    or re.search(rb"(?i)awswafintegration|awswaf\.com|window\.gokuProps|cf-chl-|challenge-platform/|captcha-delivery.com|not currently available in your area|<title[^>]*>\s*(?:access denied|sign[ -]?in|log[ -]?in)", data[:500000])):
                raise Stop("Regional, account or browser access gate.")
            if 300 <= status < 400 and loc:
                url = loc.decode()
                continue
            if status != (206 if purpose == "segment" else 200):
                raise Stop("Public request rejected or expected partial-content response unavailable.")
            if purpose == "segment" and not re.search(rb"(?im)^content-range:\s*bytes 0-(\d+)/(?:\d+|\*)\s*$", h):
                raise Stop("Unsupported byte-range response.")
            return url, data
        raise Stop("Redirect limit.")


class Scripts(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ld = []
        self.state = None
        self.mode = None

    def handle_starttag(self, tag, attrs):
        if tag == "script":
            a = dict(attrs)
            self.mode = None if a.get("src") else (a.get("type") or "inline").lower()

    def handle_endtag(self, tag):
        if tag == "script": self.mode = None

    def handle_data(self, data):
        if self.mode == "application/ld+json":
            try:
                obj = json.loads(data)
                nodes = obj.get("@graph", [obj]) if isinstance(obj, dict) else obj
                if isinstance(nodes, list): self.ld.extend(x for x in nodes if isinstance(x, dict))
            except (ValueError, RecursionError):
                pass
        elif self.mode:
            match = ASSIGNMENT.search(data)
            if match: self.state = data[match.end():]


# Parse the already published literal as an AST, never execute it. Navigate only
# the source-documented video.byId[id] fields; omit dynamic JS expressions.
AST = r"""
const fs = require("fs"), acorn = require("internal/deps/acorn/acorn/dist/acorn");
const src = fs.readFileSync(0, "utf8"), id = process.argv[1];
const get = (o, k) => o?.type === "ObjectExpression" ?
    o.properties.find(p => !p.computed && String(p.key?.name ?? p.key?.value) === k)?.value : undefined;
const literal = n => n?.type === "Literal" ? n.value : undefined;
try {
    const root = acorn.parseExpressionAt(src,0,{ecmaVersion:"latest"});
    const item = get(get(get(root,"video"),"byId"),id);
    const resources = get(item,"video_resources");
    const result = {itemFound: !!item, duration:literal(get(item,"duration")), policy:literal(get(item,"policy_match")),
        resources: (resources?.elements || []).slice(0,64).map(r => ({
            type:literal(get(r,"type")), url:literal(get(get(r,"manifest"),"url"))
        }))};
    process.stdout.write(JSON.stringify(result));
} catch { process.stdout.write("{}"); }
"""


def seconds(value):
    if type(value) in (float, int) and 0 < value < 86400:
        return float(value)
    m = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?", str(value), re.I)
    return sum(float(v or 0)*n for v,n in zip(m.groups(),(3600,60,1))) if m else None


def jwt_timing(url):
    for m in re.finditer(r"(?<![\w-])eyJ[\w-]{1,4096}\.([\w-]{1,8192})\.[\w-]+", unquote(url)):
        try:
            c = json.loads(base64.urlsafe_b64decode(m[1]+"="*(-len(m[1])%4)))
            if isinstance(c, dict) and type(c.get("exp")) is int and 0 < c["exp"] < 32503680000:
                timing = {"remainingSecondsAtProbe": c["exp"] - int(time.time())}
                if type(c.get("iat")) is int and 0 < c["iat"] < c["exp"]:
                    timing["issuedLifetimeSeconds"] = c["exp"] - c["iat"]
                return timing
        except (ValueError, RecursionError):
            pass
    return None


def inspect(url, page, label, identifier, row):
    parser = Scripts()
    parser.feed(page.decode("utf-8", "replace"))
    candidates = []
    state = {}
    if parser.state:
        node = shutil.which("node")
        if node:
            run = subprocess.run([node, "--expose-internals", "-e", AST, identifier], input=parser.state.encode(),
                                 stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=12)
            if run.stdout: state = json.loads(run.stdout)
    rows = state.get("resources", [])
    types = [r.get("type") for r in rows if isinstance(r.get("type"), str)]
    row.update(stateAssignment=bool(parser.state), selectedStateItem=bool(state.get("itemFound")),
               resourceCount=len(rows), resourceTypes=sorted({t if t in ("hlsv3","hlsv6","dash") else
                       "protected" if DRM.search(t) else "other" for t in types}))
    if state.get("policy") is False: raise Stop("Title unavailable under the published playback policy.")
    if any(DRM.search(t) for t in types): raise Stop("Protected resources advertised for the selected title.")
    for r in rows:
        if r.get("type") in ("hlsv3","hlsv6","dash") and isinstance(r.get("url"), str):
            candidates.append((urljoin(url, r["url"]), "selected title's published resource", r["type"]))
    def typed(obj, expected):
        t = obj.get("@type")
        return t == expected or (isinstance(t, list) and expected in t)
    title_type = "Movie" if label == "film" else "TVEpisode"
    titles = [o for o in parser.ld if typed(o, title_type)]
    matching = [o for o in titles if any(re.search(r"(?<!\d)"+identifier+r"(?!\d)", str(o.get(k, ""))) for k in ("url","@id","identifier"))]
    titles = matching or (titles if len(titles) == 1 else [])
    def members(v): return v if isinstance(v, list) else [v] if v else []
    def reference(v): return v.get("@id") if isinstance(v, dict) else v
    videos = [o for o in parser.ld if typed(o,"VideoObject")]
    for title in titles:
        videos.extend(o for o in members(title.get("video")) if isinstance(o, dict) and typed(o,"VideoObject") and o not in videos)
    row["jsonLd"] = []
    for v in videos[:8]:
        link = v.get("contentUrl")
        if not isinstance(link, str): continue
        u = urljoin(url, link)
        vid = v.get("@id")
        trailer = any(v == t or (vid and vid == reference(t)) for title in titles for t in members(title.get("trailer")))
        linked = any(v == t or (vid and vid == reference(t)) for title in titles for t in members(title.get("video")))
        duration = seconds(v.get("duration"))
        lengths = [seconds(x.get("duration")) for x in titles] + [seconds(state.get("duration"))]
        full_duration = bool(duration and duration >= 600 and any(n and abs(duration-n) <= max(5,n*.01) for n in lengths))
        promo = trailer or any(PROMO.search(str(v.get(k,""))) for k in ("name","description")) or PROMO.search(urlsplit(u).path)
        associated = bool(titles or state.get("itemFound")) and bool(linked or full_duration) and not promo
        media_kind = kind(u)
        row["jsonLd"].append(dict(kind=media_kind, origin=origin(u) or "external", titleVideoRelation=bool(linked),
                                  trailerOrPromo=bool(promo), durationMatched=full_duration, accepted=associated))
        if associated and media_kind in ("HLS","DASH"):
            candidates.append((u,"associated JSON-LD full title",media_kind))
    return candidates


def playlist(url, report, source, sample):
    def fetch(u, label, purpose):
        row = {"step":label, "sample":sample, "origin":origin(u), "jwtClaims":jwt_timing(u)}
        report["steps"].append(row)
        final, data = get(u, row, purpose)
        if final != u:
            row["redirectedJwtClaims"] = jwt_timing(final)
        return final, data, row
    final, data, row = fetch(url, "published-manifest", "playlist")
    row["association"] = source
    if b"ContentProtection" in data or DRM.search(data[:500000].decode("utf-8","replace")):
        raise Stop("Protected playback manifest.")
    if b"<MPD" in data[:16000]:
        row["format"] = "DASH"
        raise Stop("DASH manifest observed; ad handling and segment selection are unverified.")
    def parse(data):
        text = data.decode("utf-8-sig","replace").strip()
        if not text.startswith("#EXTM3U"): raise Stop("Expected HLS playlist.")
        for line in text.splitlines():
            if re.match(r"^#EXT-X-(?:SESSION-)?KEY:", line) and not re.search(r"(?:^|[:,])METHOD=NONE(?:,|$)",line):
                raise Stop("Encrypted or DRM-signaled HLS.")
        return text
    def next_uri(lines, prefix):
        pending = False
        for line in lines:
            line = line.strip()
            if line.startswith(prefix): pending = True
            elif pending and line and not line.startswith("#"):
                return line
        return None
    manifest = parse(data)
    row["format"] = "HLS"
    variant = next_uri(manifest.splitlines(),"#EXT-X-STREAM-INF:")
    if variant:
        final, data, row = fetch(urljoin(final,variant),"first-declared-variant","playlist")
        manifest = parse(data)
        row["format"] = "HLS"
    row["adMarkers"] = bool(AD.search(manifest))
    segment = next_uri(manifest.splitlines(),"#EXTINF:")
    if not segment: raise Stop("No first media segment identified.")
    uri = urljoin(final,segment)
    row["firstSegmentOrigin"] = origin(uri)
    row["firstSegmentJwtClaims"] = jwt_timing(uri)
    if "#EXT-X-BYTERANGE" in manifest:
        row["sample"] = sample
        row["segmentResult"] = "shared byte-range media; URI metadata only"
        return
    _, first, row = fetch(uri,"first-segment-prefix","segment")
    row["prefixBytes"] = len(first)
    row["format"] = ("MPEG-TS" if len(first)>376 and all(first[i]==0x47 for i in (0,188,376))
                     else "fragmented MP4" if first[4:8] in (b"styp",b"moof",b"ftyp") else "unrecognized")


def main():
    report = {"source":"Tubi","steps":[]}
    try:
        candidates = []
        for label, resource, identifier, slug in SAMPLES:
            for shape, path in (("published",f"/{resource}/{identifier}/{slug}"), ("canonical",f"/{resource}/{identifier}/")):
                row = {"step":f"{label}-{shape}"}
                report["steps"].append(row)
                final, data = get(SITE+path,row,"page")
                found = inspect(final,data,label,identifier,row)
                if found:
                    row["resourceHosts"] = sorted({origin(c[0]) for c in found if origin(c[0])})
                    available = [c for c in found if origin(c[0])]
                    if not available: raise Stop("Associated resources did not expose a usable HTTPS hostname.")
                    choice = next((c for c in available if c[2] in ("hlsv3","hlsv6","HLS")),available[0])
                    candidates.append((label, choice))
                    break
        if not candidates: raise Stop("No associated full-title manifest published by the sampled pages.")
        hosts = {origin(c[0]) for _, c in candidates}
        if len(hosts) == 1 and first_party(next(iter(hosts))):
            report["commonFirstPartyResourceHost"] = next(iter(hosts))
        for label, (url, association, _) in candidates:
            playlist(url,report,association,label)
        report["outcome"] = "Sampled original playback data. Runtime token renewal and device playback remain unverified."
    except Stop as exc: report["outcome"] = str(exc)
    except (ValueError, OSError, subprocess.TimeoutExpired, RecursionError):
        report["outcome"] = "Unexpected transport or document format; raw details withheld."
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