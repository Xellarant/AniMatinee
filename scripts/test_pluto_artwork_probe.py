#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Probe Pluto US artwork using curl and Python 3.9+.

Run on a US connection: python scripts/probe_pluto_artwork.py
Save the redacted JSON: python scripts/probe_pluto_artwork.py > pluto-artwork.json
Guest and VOD requests follow Test-PlutoVod.ps1 and Bnyro/GermanProviders
at 2589f45f9cace1e01ac53d82a825a1a8d400b070. No image URL is synthesized.
"""

import datetime
import json
import re
import shutil
import struct
import subprocess
import sys
import uuid
from urllib.parse import unquote, urlencode, urlsplit


TARGET = "Yowamushi Pedal"
ART = re.compile(r"artwork|keyart|fanart|poster|cover|thumb|image|tile|hero|landscape|"
                 r"backdrop|background|screenshot|still|portrait|banner|logo", re.I)
KEY = re.compile(r"[A-Za-z][A-Za-z0-9_-]{0,63}")
TOKEN = re.compile(r"[A-Za-z0-9._~+/=-]{1,16384}")
ITEM_ID = re.compile(r"[A-Za-z0-9_-]{1,128}")
RATIO = re.compile(r"\d{1,5}(?:\.\d{1,4})?(?:\s*[:/xX]\s*\d{1,5}(?:\.\d{1,4})?)?")
HOST = re.compile(r"(?:[a-z0-9-]+\.)+[a-z]{2,63}")
MARKER = b"\nANIMATINEE-CURL:"


class Stopped(Exception):
    """Only fixed messages and integer HTTP statuses may be reported."""


def web_host(url):
    if not isinstance(url, str) or any(ord(c) < 33 or c in '"\\' for c in url):
        return None
    try:
        parts = urlsplit(url)
        host = parts.hostname or ""
        if (parts.scheme == "https" and parts.port in (None, 443) and parts.username is None
                and parts.password is None and not parts.fragment and HOST.fullmatch(host)
                and not host.endswith((".localhost", ".local", ".internal", ".home", ".lan"))):
            return host
    except ValueError:
        pass
    return None


def pluto_host(url):
    host = web_host(url)
    return host and (host == "pluto.tv" or host.endswith(".pluto.tv"))


def curl(url, limit, token=None):
    if not web_host(url) or (token and (not pluto_host(url) or not TOKEN.fullmatch(token))):
        raise Stopped("Invalid request destination or guest credential.")
    config = f'url = "{url}"\n'
    if token:
        config += f'header = "Authorization: Bearer {token}"\n'
    cmd = [shutil.which("curl.exe") or shutil.which("curl") or "curl", "--disable", "--silent",
           "--globoff", "--proto", "=https", "--connect-timeout", "6", "--max-time", "15",
           "--max-filesize", str(limit), "--write-out", "\nANIMATINEE-CURL:%{http_code} %{content_type}",
           "--config", "-"]
    # This process has no cookie jar, redirect following, or credentials on the command line.
    with subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
        try:
            proc.stdin.write(config.encode("utf-8"))
            proc.stdin.close()
            data = proc.stdout.read(limit + 2048)
            if len(data) >= limit + 2048:
                proc.kill()
                raise Stopped("Response exceeded the probe size limit.")
            if proc.wait(timeout=18):
                raise Stopped("Curl transport or response-size failure.")
        finally:
            if proc.poll() is None:
                proc.kill()
    body, marker, trailer = data.rpartition(MARKER)
    match = re.fullmatch(rb"(\d{3}) ([^\r\n]*)", trailer)
    if not marker or not match:
        raise Stopped("Curl returned no readable status.")
    mime = match[2].split(b";", 1)[0].strip().lower()
    mime = mime.decode("ascii") if re.fullmatch(rb"[a-z0-9.+-]+/[a-z0-9.+-]+", mime) else None
    return int(match[1]), mime, body


def metadata(step, url, token=None):
    status, _, body = curl(url, 25 * 1024 * 1024, token)
    if status != 200:
        raise Stopped(f"{step} returned HTTP {status}.")
    try:
        return json.loads(body)
    except (ValueError, UnicodeError):
        raise Stopped(f"{step} returned unreadable JSON.") from None


def magic(body):
    if body.startswith(b"\xff\xd8\xff"):
        return "JPEG"
    if body.startswith(b"\x89PNG\r\n\x1a\n"):
        return "PNG"
    if body[:6] in (b"GIF87a", b"GIF89a"):
        return "GIF"
    if body[:4] == b"RIFF" and body[8:12] == b"WEBP":
        return "WebP"
    if body[4:8] == b"ftyp" and any(x in body[8:32] for x in (b"avif", b"avis")):
        return "AVIF"
    return None


def dimensions(body, kind):
    if kind == "PNG" and len(body) >= 24 and body[12:16] == b"IHDR":
        return struct.unpack(">II", body[16:24])
    if kind == "GIF" and len(body) >= 10:
        return struct.unpack("<HH", body[6:10])
    if kind == "WebP" and len(body) >= 30 and body[12:16] == b"VP8X":
        return tuple(1 + int.from_bytes(body[i:i+3], "little") for i in (24, 27))
    if kind == "JPEG":
        i = 2
        while i + 9 <= len(body) and body[i] == 255:
            marker = body[i+1]
            if marker in (0xD9, 0xDA):
                break
            if marker in (0xC0, 0xC1, 0xC2, 0xC3):
                height, width = struct.unpack(">HH", body[i+5:i+9])
                return width, height
            size = int.from_bytes(body[i+2:i+4], "big")
            if size < 2:
                break
            i += size + 2
    return None


def image_sample(url):
    try:
        status, mime, body = curl(url, 6 * 1024 * 1024)
    except Stopped as error:
        return {"error": str(error)}
    kind = magic(body)
    result = {"host": web_host(url), "http": status, "contentType": mime, "magic": kind}
    size = dimensions(body, kind)
    if size:
        result["pixels"] = size
    return result


def measurements(obj):
    values = {}
    for key, value in obj.items():
        if key.lower() in ("height", "width", "originalheight", "originalwidth"):
            if type(value) is int and 0 < value <= 100000:
                values[key] = value
            elif isinstance(value, str) and re.fullmatch(r"[0-9]{1,5}", value):
                values[key] = value
        if key.lower() in ("aspectratio", "aspect", "ratio", "size", "dimensions") and RATIO.fullmatch(str(value)):
            values[key] = value
    return values


def artwork(items, token, cache):
    # Discover and record actual artwork keys, including empty fields. A sample is
    # chosen per schema path and reported aspect/size, then shared across repeated URLs.
    paths = {}
    sources = {}

    def walk(value, path, inside, hints, depth):
        if depth > 8:
            return
        if inside:
            kind = ("object" if isinstance(value, dict) else "array" if isinstance(value, list)
                    else "string" if isinstance(value, str) else "null" if value is None else "scalar")
            paths.setdefault(path, set()).add(kind)
        if isinstance(value, dict):
            context = {**hints, **measurements(value)} if inside else {}
            for key, child in value.items():
                if KEY.fullmatch(key) and key.lower() not in {
                    "stitched", "episodes", "seasons", "items", "categories", "trailer", "trailers", "drm", "license"
                }:
                    walk(child, f"{path}.{key}" if path else key, inside or bool(ART.search(key)), context, depth+1)
        elif isinstance(value, list):
            for child in value[:64]:
                walk(child, path + "[]", inside, hints, depth+1)
        elif inside and web_host(value) and token not in value and token not in unquote(value):
            key = path, tuple(sorted(hints.items()))
            sources.setdefault(key, value)

    for item in items:
        walk(item, "", False, {}, 0)
    samples = []
    for (path, hints), url in sorted(sources.items(), key=lambda row: str(row[0])):
        if url not in cache:
            if len(cache) >= 100:
                raise Stopped("Artwork sample limit reached.")
            cache[url] = image_sample(url)
        samples.append({"path": path, "metadata": dict(hints), "anonymousGet": cache[url]})
    return {"paths": {p: sorted(types) for p, types in sorted(paths.items())}, "samples": samples}


def probe(report):
    params = {"appName": "web", "appVersion": "9.22.0", "deviceVersion": "142.0.0", "deviceModel": "web",
              "deviceMake": "firefox", "clientID": str(uuid.uuid4()), "clientModelNumber": "1.0.0"}
    boot = metadata("Guest start", "https://boot.pluto.tv/v4/start?" + urlencode(params))
    if boot.get("isSuspicious") is not False:
        raise Stopped("Guest start was gated or returned an unexpected shape.")
    if boot["session"].get("countryCode") != "US":
        raise Stopped("Guest session was assigned outside the US.")
    token = boot.get("sessionToken")
    vod = boot["servers"].get("vod")
    if not isinstance(token, str) or not TOKEN.fullmatch(token) or not pluto_host(vod) or urlsplit(vod).query:
        raise Stopped("Guest start returned unusable credentials or VOD server.")
    vod = vod.rstrip("/")
    shelves = metadata("VOD categories", vod + "/v4/vod/categories?includeItems=true", token)["categories"]
    candidates = sorted(shelves, key=lambda s: not re.search(r"\banime\b", s.get("name", ""), re.I))
    items = [item for shelf in candidates for item in shelf["items"] if isinstance(item, dict)
             and isinstance(item.get("_id"), str) and ITEM_ID.fullmatch(item["_id"])]
    series = [i for i in items if i.get("type") == "series" and TARGET.casefold() in str(i.get("name")).casefold()]
    series.sort(key=lambda i: str(i.get("name")).casefold() != TARGET.casefold())
    movie = next((i for i in items if i.get("type") == "movie"), None)
    selection = {"series": series[0] if series else None, "movie": movie}
    report["targetSeriesFound"] = bool(series)
    selected = {k: item for k, item in selection.items() if item}
    if not selected:
        raise Stopped("Neither the target series nor a representative movie was present.")
    cache = {}
    contexts = report["contexts"]
    for role, item in selected.items():
        contexts[role + ".listing"] = artwork([item], token, cache)
    ids = ",".join(item["_id"] for item in selected.values())
    details = metadata("VOD items", vod + "/v4/vod/items?" + urlencode({"ids": ids}), token)
    for role, item in selected.items():
        matching = [d for d in details if d.get("_id") == item["_id"]]
        contexts[role + ".detail"] = artwork(matching, token, cache) if matching else {"absent": True}
    if series:
        seasons = metadata("Series seasons", vod + "/v4/vod/series/" + series[0]["_id"] + "/seasons", token)
        contexts["series.seasonsRoot"] = artwork([seasons], token, cache)
        episodes = [e for season in seasons["seasons"] for e in season["episodes"] if isinstance(e, dict)]
        contexts["series.episodes"] = artwork(episodes[:3], token, cache) if episodes else {"absent": True}
    report["outcome"] = "completed" if series and movie else "partial"


def main():
    report = {"checkedUtc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "targetSeries": TARGET, "outcome": "stopped", "contexts": {}}
    try:
        probe(report)
    except Stopped as error:
        report["reason"] = str(error)
    except (AttributeError, KeyError, TypeError, ValueError, OSError, subprocess.SubprocessError):
        report["reason"] = "Unexpected metadata shape or local curl execution failure."
    print(json.dumps(report, indent=2))
    return 0 if report["outcome"] == "completed" else 1


if __name__ == "__main__":
    sys.exit(main())


if __name__ != "__main__":
    import unittest

    class LiveArtworkCheck(unittest.TestCase):
        def test_pluto_artwork(self):
            report = {"contexts": {}}
            try:
                probe(report)
            except Stopped as error:
                self.fail(str(error))
            for context, result in report["contexts"].items():
                print("ARTWORK", context, json.dumps(result, separators=(",", ":")), flush=True)
            print("ARTWORK SUMMARY", report["outcome"], report["targetSeriesFound"], flush=True)
            self.assertEqual(report["outcome"], "completed")