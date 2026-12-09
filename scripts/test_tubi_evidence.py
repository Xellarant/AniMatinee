# SPDX-License-Identifier: GPL-3.0-or-later
"""Inspect two published Tubi title pages and their unmodified HLS without calling an ad service."""
import json
import re
import shutil
import subprocess
import tempfile
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin, urlsplit


PAGES = [
    ("film", "100039332", "https://tubitv.com/movies/100039332/ghost-stories"),
    ("episode", "200224039", "https://tubitv.com/tv-shows/200224039/s01-e01-amanojaku-tonight-the-spirits-will-be-resurrected"),
]
MEDIA_HOSTS = {"nc-fa.tubi.video", "nc-cf.tubi.video"}
ASSIGN = re.compile(r"(?:^|[;\s])window\.__data\s*=\s*")
SIGNALS = {
    "cue": r"^#EXT-X-CUE-(?:IN|OUT)\b",
    "scte35": r"^#(?:EXT-OATCLS-SCTE35|EXT-X-SCTE35|EXT-X-SPLICEPOINT-SCTE35)\b",
    "adDateRange": r"^#EXT-X-DATERANGE:.*(?:SCTE35|interstitial|CLASS=\"[^\"]*advert)",
    "discontinuity": r"^#EXT-X-DISCONTINUITY$",
}


class Stop(Exception):
    pass


def fetch(url, allowed, row, byte_range=None):
    p = urlsplit(url)
    if (p.scheme != "https" or p.hostname not in allowed or p.port not in (443, None)
            or p.username is not None or p.password is not None or p.fragment
            or re.search(r'[\s"\\\x00-\x1f]', url)):
        raise Stop("Unexpected public origin or URL format.")
    with tempfile.TemporaryDirectory() as tmp:
        body, hdr = Path(tmp, "body"), Path(tmp, "headers")
        cmd = [shutil.which("curl.exe") or shutil.which("curl") or "curl", "-q", "-s", "--globoff",
               "--proto", "=https", "--connect-timeout", "5", "--max-time", "20",
               "--max-filesize", "512" if byte_range else "6291456",
               "-o", str(body), "-D", str(hdr), "-w", "%{http_code}", "--config", "-"]
        if byte_range:
            cmd.extend(["--range", f"{byte_range[0]}-{byte_range[1]}"])
        proc = subprocess.run(cmd, input=('url = "' + url + '"\n').encode(), stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, timeout=24)
        code = int(proc.stdout) if re.fullmatch(rb"\d{3}", proc.stdout) else 0
        row["http"] = code
        if proc.returncode or code != (206 if byte_range else 200):
            raise Stop(f"Ordinary curl returned HTTP {code} or failed.")
        data, headers = body.read_bytes(), hdr.read_bytes()
        if re.search(rb"(?im)^x-amzn-waf-action:\s*(?:captcha|challenge)|^cf-mitigated:\s*challenge", headers):
            raise Stop("Access challenge.")
        if byte_range:
            m = re.search(rb"(?im)^content-range:\s*bytes (\d+)-(\d+)/(\d+|\*)\s*$", headers)
            if (not m or (int(m[1]), int(m[2])) != byte_range or len(data) != byte_range[1] - byte_range[0] + 1):
                raise Stop("Incomplete or mismatched byte range.")
        return data


class State(HTMLParser):
    def __init__(self):
        super().__init__()
        self.inline = False
        self.data = None

    def handle_starttag(self, tag, attrs):
        if tag == "script":
            self.inline = not dict(attrs).get("src")

    def handle_endtag(self, tag):
        if tag == "script":
            self.inline = False

    def handle_data(self, raw):
        match = ASSIGN.search(raw) if self.inline else None
        if match:
            self.data = raw[match.end():]


# Read published literals as syntax, never execute the page. Report values only for
# explicitly numeric timing fields. Request URLs stay between this process and curl.
INSPECT = r"""
const fs=require('fs'), acorn=require('internal/deps/acorn/acorn/dist/acorn');
const root=acorn.parseExpressionAt(fs.readFileSync(0,'utf8'),0,{ecmaVersion:'latest'});
const entries=n=>(n?.type==='ObjectExpression'?n.properties:[]).filter(p=>!p.computed && p.key)
  .map(p=>[String(p.key.name ?? p.key.value),p.value]);
const get=(n,k)=>entries(n).find(p=>p[0]===k)?.[1];
const val=n=>n?.type==='Literal'?n.value:undefined;
const item=get(get(get(root,'video'),'byId'),process.argv[1]);
const rows=[], ads=/^(?:ads?|ad[BsMPTUSCF][A-Z_a-z]*|ad_[a-z0-9_]+|advert[a-z0-9_]*|pre_?rolls?|mid_?rolls?|post_?rolls?|breaks?|break_?points?|cue_?points?|ssai|csai|vmap|vast|ima|scte35)$/;
const childName=k=>k.replace(/([a-z])([A-Z])/g,'$1_$2').toLowerCase();
const timing=/^(?:start|end|offset|time|timestamp|position|duration|start_time|end_time|start_offset|offset_seconds|time_offset|elapsed_time|break_time)$/;
const scheduling=/break|roll|offset|cuepoint|cue_point|schedule|position|duration/i;
function inspect(n,path,depth=0,ad=false) {
  if (!n || depth>5 || rows.length>=72) return;
  for(const [key,child] of entries(n)) {
    if(!/^[A-Za-z][A-Za-z0-9_]{0,42}$/.test(key)) continue;
    const named=ads.test(key)||ads.test(childName(key));
    const safeChild=ad && (timing.test(childName(key)) || /^(?:enabled|type|url|urls|tag|id|xml|pods?|slots?|schedules?|markers?)$/.test(childName(key)));
    if(!named&&!safeChild) continue;
    const p=path+'.'+key, v=val(child);
    const field={path:p,kind:child.type==='ArrayExpression'?'array':child.type==='ObjectExpression'?'object':typeof v};
    if(child.type==='ArrayExpression') {
      const elems=child.elements.filter(Boolean);
      field.count=elems.length;
      if(scheduling.test(key)&&elems.length && elems.every(x=>Number.isFinite(val(x))&&val(x)>=0&&val(x)<86400000))
        field.firstTimingValues=elems.slice(0,3).map(val);
      if(elems[0]) inspect(elems[0],p+'[]',depth+1,true);
    } else if(child.type==='ObjectExpression') {
      field.propertyCount=entries(child).length;
      inspect(child,p,depth+1,true);
    } else if(typeof v==='boolean') field.enabled=v;
    else if(typeof v==='number' && timing.test(childName(key)) && v>=0 && v<86400000) field.timingValue=v;
    else if(typeof v==='string') field.nonempty=!!v;
    rows.push(field);
  }
}
inspect(item,'selectedTitle');
const resources=get(item,'video_resources')?.elements||[];
for(const r of resources) inspect(r,'selectedTitle.video_resources[]');
// Distinguish application-wide ad configuration from evidence specific to this title.
inspect(root,'application');
const hls=resources.find(r=>val(get(r,'type'))==='hlsv6');
process.stdout.write(JSON.stringify({found:!!item,policy:val(get(item,'policy_match')),
  adFields:rows, media:val(get(get(hls,'manifest'),'url'))}));
"""


def lines_of(body):
    lines = body.decode("utf-8-sig").strip().splitlines()
    if not lines or lines[0].strip() != "#EXTM3U":
        raise Stop("Unexpected playlist format.")
    for line in lines:
        if (line.startswith(("#EXT-X-KEY:", "#EXT-X-SESSION-KEY:"))
                and not re.search(r"(?:^|[:,])METHOD=NONE(?:,|$)", line)):
            raise Stop("Encrypted playlist; stopped before requesting media.")
    return [line.strip() for line in lines]


def first_range(lines):
    media = False
    bounds = None
    for line in lines:
        if line.startswith("#EXTINF:"):
            media = True
        if media and line.startswith("#EXT-X-BYTERANGE:"):
            m = re.fullmatch(r"#EXT-X-BYTERANGE:(\d+)@(\d+)", line)
            if not m or not 0 < int(m[1]) < 2**61 or not 0 <= int(m[2]) < 2**61:
                return None
            size, offset = int(m[1]), int(m[2])
            bounds = (offset, offset + min(512, size) - 1)
        if media and line and not line.startswith("#"):
            return (line, bounds) if bounds else None
    return None


def part(report, role):
    row = {"request": role}
    report["requests"].append(row)
    return row


def examine(report, identifier, url):
    state = State()
    state.feed(fetch(url, {"tubitv.com"}, part(report, "title")).decode("utf-8", "replace"))
    if not state.data:
        raise Stop("No published application state.")
    node = subprocess.run(["node", "--expose-internals", "-e", INSPECT, identifier], input=state.data.encode(),
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=12)
    if node.returncode:
        raise Stop("Public state could not be read as literals.")
    info = json.loads(node.stdout)
    report["adFields"] = info["adFields"]
    if not info["found"] or info.get("policy") is False or not isinstance(info.get("media"), str):
        raise Stop("Selected title has no eligible published HLS manifest.")
    original = info["media"]
    master = lines_of(fetch(original, MEDIA_HOSTS, part(report, "originalHls")))
    for i, line in enumerate(master[:-1]):
        if line.startswith("#EXT-X-STREAM-INF:") and not master[i+1].startswith("#"):
            original = urljoin(original, master[i+1])
            playlist = lines_of(fetch(original, MEDIA_HOSTS, part(report, "firstVariant")))
            break
    else:
        playlist = master
    report["masterSignals"] = {k:sum(bool(re.search(v,l,re.I)) for l in master) for k,v in SIGNALS.items()}
    report["variantSignals"] = {k:sum(bool(re.search(v,l,re.I)) for l in playlist) for k,v in SIGNALS.items()}
    sample = first_range(playlist)
    if not sample:
        report["segment"] = "First media segment did not declare an explicit range offset."
        return
    uri, bounds = sample
    data = fetch(urljoin(original, uri), MEDIA_HOSTS, part(report, "firstDeclaredRangePrefix"), bounds)
    report["segment"] = {"prefixBytes":len(data), "matchedContentRange":True, "format":
                         "fragmented MP4" if data[4:8] in (b"moof", b"styp", b"ftyp", b"sidx") else
                         "MPEG-TS" if len(data)>376 and all(data[i]==0x47 for i in (0,188,376)) else "unclassified"}


def main():
    result = []
    for label, identifier, url in PAGES:
        report = {"sample": label, "requests":[]}
        result.append(report)
        try:
            examine(report, identifier, url)
        except Stop as error:
            report["stop"] = str(error)
            break
        except (OSError, ValueError, KeyError, TypeError, subprocess.TimeoutExpired, RecursionError):
            report["stop"] = "Unexpected format or local transport failure."
            break
    print(json.dumps({"samples":result}, separators=(",", ":")))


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
            print("TUBI_AD_EVIDENCE " + json.dumps(json.loads(result.stdout), separators=(",", ":")), flush=True)