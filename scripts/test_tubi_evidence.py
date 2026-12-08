# SPDX-License-Identifier: GPL-3.0-or-later
"""Sample five public Tubi HTML documents. Standard library + curl; stdout is redacted JSON."""
import json
import re
import shutil
import subprocess
import tempfile
from collections import Counter
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin, urlsplit


SITE = "https://tubitv.com"
PAGES = {
    "movies": "/movies",
    "search": "/search/Ghost%20Stories",
    "series": "/series/300016333/ghost-stories-dubbed",
    "film": "/movies/100039332/ghost-stories",
    "episode": "/tv-shows/200224039/s01-e01-amanojaku-tonight-the-spirits-will-be-resurrected",
}
ROUTE = re.compile(r"^/(movies|series|tv-shows)/[0-9]+/[a-z0-9][a-z0-9_-]*/?$", re.I)
VOID = set("area base br col embed hr img input link meta param source track wbr".split())
HEADINGS = {"h1", "h2", "h3", "h4", "h5", "h6"}
MEDIA_TYPES = {"Movie", "TVSeries", "TVSeason", "TVEpisode", "VideoObject", "CreativeWorkSeries"}
FIELDS = {"name", "headline", "description", "duration", "timeRequired", "genre", "category",
          "contentRating", "seasonNumber", "episodeNumber", "numberOfSeasons", "numberOfEpisodes",
          "partOfSeason", "partOfSeries", "containsSeason", "episode", "image", "thumbnailUrl"}
EPISODE = re.compile(r"\b(?:S\d{1,3}\s*[:.\-]?\s*E\d{1,4}|Season\s+\d{1,3}(?:\s*[:,.-]?\s*Episode\s+\d{1,4})?)\b", re.I)
GATE = re.compile(r"verify (?:that )?you are human|checking your browser|access denied|just a moment"
                  r"|(?:must|need to|please) (?:sign|log) in to (?:watch|continue)"
                  r"|not (?:currently )?available in (?:your|this) (?:region|country|area)", re.I)


class Stop(Exception):
    pass


def label(value, limit=144):
    if not isinstance(value, str):
        return None
    value = " ".join(value.split())
    if not value or re.search(r"(?i)://|www\.|mailto:|[?&][\w.-]+=|\S+@\S+\.\w+|[A-Za-z0-9_=-]{40,}|(?:^|\s)//?\S+", value):
        return None
    return value if len(value) <= limit else None


def summary(value):
    if not isinstance(value, str):
        return None
    words = value.split()
    return label(" ".join(words[:14]) + ("…" if len(words) > 14 else ""))


def keep(items, value):
    if value and value not in items and len(items) < 2:
        items.append(value)


def shape(href):
    try:
        u = urlsplit(urljoin(SITE, href or ""))
        if u.scheme == "https" and u.hostname in ("tubitv.com", "www.tubitv.com") and not u.username and u.port in (None, 443):
            m = ROUTE.fullmatch(u.path)
            if m:
                return f"/{m[1].lower()}/<id>/<slug>"
    except ValueError:
        pass
    return None


class Catalog(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.stack = []
        self.anchors = {}
        self.types = Counter()
        self.fields = set()
        self.records = {}
        self.ld_count = 0
        self.visible = {"headings": [], "episodeLabels": [], "metadata": {}}
        self.blocked = False

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        hidden = bool(self.stack and self.stack[-1]["hidden"]) or tag in {"style", "template", "noscript"} or "hidden" in a or a.get("aria-hidden") == "true"
        anchor = self.stack[-1]["anchor"] if self.stack and not hidden else None
        heading = self.stack[-1]["heading"] if self.stack and not hidden else None
        own = None
        if tag == "a" and not hidden and (route := shape(a.get("href"))):
            own = anchor = {"shape": route, "text": [], "labels": {}, "images": set()}
            for key in ("title", "aria-label"):
                if (v := label(a.get(key))):
                    anchor["labels"]["a[" + key + "]"] = v
        if tag in HEADINGS or tag == "title":
            heading = []
        if anchor and tag in {"img", "source"}:
            for key, value in attrs:
                if value and (key in {"src", "srcset", "data-src", "data-srcset"} or re.fullmatch(r"data-(?:lazy|original)(?:-src(?:set)?)?", key)):
                    anchor["images"].add(tag + "[" + key + "]")
            for key in ("alt", "title", "aria-label"):
                if (v := label(a.get(key))):
                    anchor["labels"].setdefault(tag + "[" + key + "]", v)
        if tag == "meta" and not hidden:
            prop = (a.get("property") or a.get("name") or "").lower()
            value = a.get("content")
            if value and prop in {"og:title", "og:description", "description", "og:image", "video:duration", "og:video:duration", "video:tag"}:
                v = True if prop == "og:image" else (summary(value) if "description" in prop else label(value))
                if v:
                    self.visible["metadata"].setdefault(prop, v)
        if tag not in VOID:
            ld = tag == "script" and not a.get("src") and (a.get("type") or "").lower().split(";")[0].strip() == "application/ld+json"
            self.stack.append({"tag": tag, "hidden": hidden or tag == "script", "anchor": anchor, "own": own,
                               "heading": heading, "ld": [] if ld and not hidden else None})

    def handle_data(self, text):
        if not self.stack:
            return
        node = self.stack[-1]
        if node["ld"] is not None:
            node["ld"].append(text)
        if node["hidden"]:
            return
        if GATE.search(text):
            self.blocked = True
        if node["anchor"]:
            node["anchor"]["text"].append(text)
        if node["heading"] is not None:
            node["heading"].append(text)
        if EPISODE.search(text):
            keep(self.visible["episodeLabels"], label(text))

    def handle_endtag(self, tag):
        if tag in VOID:
            return
        match = next((i for i in range(len(self.stack) - 1, -1, -1) if self.stack[i]["tag"] == tag), None)
        if match is None:
            return
        for node in reversed(self.stack[match:]):
            if node["ld"] is not None:
                self.ld_count += 1
                try:
                    self.inspect_ld(json.loads("".join(node["ld"])))
                except (ValueError, RecursionError):
                    pass
            if node["hidden"]:
                continue
            if node["tag"] in HEADINGS or node["tag"] == "title":
                text = label(" ".join(node["heading"]))
                if text:
                    if node["tag"] == "title":
                        self.visible["documentTitle"] = text
                        self.blocked |= bool(re.match(r"^(?:sign[ -]?in|log[ -]?in|captcha|security check)\b", text, re.I))
                    else:
                        keep(self.visible["headings"], text)
                        if node["anchor"]:
                            node["anchor"]["labels"].setdefault("heading", text)
            if node["own"]:
                self.finish_anchor(node["own"])
        del self.stack[match:]

    def finish_anchor(self, card):
        group = self.anchors.setdefault(card["shape"], {"count": 0, "labelSources": Counter(),
                                                       "imageAttributes": Counter(), "examples": []})
        group["count"] += 1
        text = label(" ".join(card["text"]))
        if text:
            card["labels"]["a text"] = text
        group["labelSources"].update(card["labels"].keys())
        group["imageAttributes"].update(card["images"])
        keep(group["examples"], card["labels"])

    def inspect_ld(self, value):
        if isinstance(value, list):
            for child in value:
                self.inspect_ld(child)
        elif isinstance(value, dict):
            types = value.get("@type", [])
            for typ in types if isinstance(types, list) else [types]:
                if not isinstance(typ, str):
                    continue
                typ = typ.rsplit("/", 1)[-1]
                if not re.fullmatch("[A-Za-z][A-Za-z0-9]{0,32}", typ):
                    continue
                self.types[typ] += 1
                if typ not in MEDIA_TYPES:
                    continue
                row = {}
                for key in sorted(FIELDS.intersection(value)):
                    field = value[key]
                    self.fields.add(typ + "." + key)
                    if key in {"image", "thumbnailUrl", "partOfSeason", "partOfSeries", "containsSeason", "episode"}:
                        if isinstance(field, dict):
                            for sub in ("@type", "name", "seasonNumber", "episodeNumber", "url", "contentUrl"):
                                if sub in field:
                                    self.fields.add(typ + "." + key + "." + sub)
                                    if sub in {"name", "seasonNumber", "episodeNumber"}:
                                        nested = field[sub]
                                        if type(nested) is int or label(nested):
                                            row[key + "." + sub] = nested if type(nested) is int else label(nested)
                        continue
                    if key == "description":
                        sample = summary(field)
                    elif isinstance(field, list):
                        sample = [label(v) for v in field[:3] if label(v)]
                    else:
                        sample = field if type(field) is int else label(field)
                    if sample is not None and sample != []:
                        row[key] = sample
                if row:
                    keep(self.records.setdefault(typ, []), row)
            for child in value.values():
                if isinstance(child, (list, dict)):
                    self.inspect_ld(child)


def fetch(path, row):
    with tempfile.TemporaryDirectory() as tmp:
        headers = Path(tmp, "headers")
        p = subprocess.run([shutil.which("curl.exe") or shutil.which("curl") or "curl", "-q", "-s", "--globoff",
                            "--proto", "=https", "--connect-timeout", "6", "--max-time", "25", "--max-filesize", "8388608",
                            "-D", str(headers), "-w", "\n%{http_code}", SITE + path], capture_output=True, timeout=28)
        body, _, tail = p.stdout.rpartition(b"\n")
        status = int(tail) if re.fullmatch(rb"[0-9]{3}", tail) else 0
        row["http"] = status
        if p.returncode:
            raise Stop("Transport or response size limit.")
        if status != 200:
            raise Stop("Public HTML request returned a redirect or unsuccessful status.")
        if re.search(rb"(?im)^(?:cf-mitigated:\s*challenge|x-amzn-waf-action:\s*(?:challenge|captcha))", headers.read_bytes()):
            raise Stop("Browser verification or access challenge.")
        if not re.search(rb"(?i)<(?:!doctype html|html)(?:\s|>)", body[:4096]):
            raise Stop("Expected a public HTML document.")
        return body.decode("utf-8", "replace")


def main():
    report = {"pages": []}
    try:
        for name, route in PAGES.items():
            row = {"page": name}
            report["pages"].append(row)
            parser = Catalog()
            parser.feed(fetch(route, row))
            parser.close()
            if parser.blocked:
                raise Stop("Public page indicates an account, regional or browser access gate.")
            if not parser.anchors and not parser.types:
                raise Stop("No public catalog anchors or typed JSON-LD on this page.")
            row.update(anchors=parser.anchors, jsonLd={"scripts": parser.ld_count, "types": parser.types,
                      "fieldPaths": sorted(parser.fields), "examples": parser.records}, visible=parser.visible)
        report["outcome"] = "completed"
    except Stop as error:
        report["outcome"] = str(error)
    except (OSError, ValueError, RecursionError, subprocess.TimeoutExpired):
        report["outcome"] = "Unexpected document or transport failure."
    print(json.dumps(report, ensure_ascii=True))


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
            print("TUBI_CATALOG_EVIDENCE " + json.dumps(json.loads(result.stdout), separators=(",", ":")), flush=True)