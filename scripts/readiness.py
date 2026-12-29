"""Report Dev candidates for human review. Never write to either catalog."""
import argparse
from contextlib import nullcontext
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import subprocess
from zoneinfo import ZoneInfo
import zipfile

import health
import releases

ROOT = Path(__file__).resolve().parents[1]
HISTORY = ROOT / "docs/maintenance/readiness"
LA = ZoneInfo("America/Los_Angeles")
REPO = "Xellarant/AniMatinee"
# Public signing identity independently checked against Dev 139, 147 and 213.
CERT = "0e0cce8660f925653ecc0c672b8dce4c3614a3f3a58e5c601a943de9cc0f6add"
# Independent minimum inventory from docs/feature-regressions.md.
REQUIRED_HOMES = {
    "AniWave": {"AniWave"},
    "Cineverse": {"RetroCrush", "Midnight Pulp"},
    "PlutoTV": {"Pluto TV"},
}
CHECKS = ("tests", "home", "search", "metadata", "playback", "known_issues", "regressions")
ERRORS = (OSError, ValueError, TypeError, KeyError, subprocess.CalledProcessError, zipfile.BadZipFile)


def template(entry):
    return dict(version=entry["version"], fileHash=entry["fileHash"],
                **dict.fromkeys((*CHECKS, "google_tv"), "unknown"), evidence="")


def history(folder, name, entry, published, now):
    rows = {}
    for path in sorted(folder.glob("????-??-??.json")):
        day = datetime.strptime(path.stem, "%Y-%m-%d").date()
        if day < published.astimezone(LA).date() or day > now.astimezone(LA).date():
            continue
        record = releases.read_json(path)
        if name not in record:
            continue
        row = record[name]
        if (row["version"], row["fileHash"]) != (entry["version"], entry["fileHash"]):
            continue
        for key in (*CHECKS, "google_tv"):
            if row.get(key) not in ("pass", "fail", "unknown"):
                raise ValueError("Invalid check result")
        if not isinstance(row.get("evidence"), str) or not row["evidence"].strip():
            raise ValueError("Missing evidence")
        rows[day] = row
    return rows


def assess(rows, published, now, nightly=None):
    today = now.astimezone(LA).date()
    day = today
    if nightly is not None and today not in rows and now.astimezone(LA).hour < 6:
        day -= timedelta(days=1)
    latest = rows.get(day, {})
    device = "unknown"
    since = published
    unresolved = set()
    streak = 0
    for date, row in sorted(rows.items()):
        if date > day:
            continue
        # history() limits these records to one exact build. Only confirmed
        # failures reset its credit. Missing or partial days earn nothing.
        failed = {key for key in (*CHECKS, "google_tv") if row[key] == "fail"}
        unresolved.update(failed)
        unresolved.difference_update(key for key in (*CHECKS, "google_tv") if row[key] == "pass")
        if failed:
            streak = 0
            # Daily records have no time of day. Count from the end of the failure day.
            end = datetime.combine(date + timedelta(days=1), datetime.min.time(), LA)
            since = max(since, end.astimezone(timezone.utc))
        elif all(row[key] == "pass" for key in CHECKS):
            streak = min(streak + 1, 3)
        if row["google_tv"] != "unknown":
            device = row["google_tv"]

    hours = max(0, int((now - since).total_seconds() // 3600))
    pending = [key for key in CHECKS if latest.get(key, "unknown") == "unknown"]
    progress = f"{streak}/3 days"
    if pending and not unresolved:
        progress += " (paused)"
    if nightly and nightly != "pass":
        pending.append("nightly home " + nightly)
    if hours < 72 or streak < 3:
        pending.append("observation incomplete")
    details = [f"{hours}h/72h", progress, "Google TV " + device]
    if unresolved:
        details.append("failed " + ", ".join(sorted(unresolved)))
    if pending:
        details.append("pending " + ", ".join(pending))
    if unresolved:
        status = "🔴 Blocked by regression" if "regressions" in unresolved else "🔴 Blocked by failed check"
    elif pending:
        status = "🟡 Gathering evidence"
    elif device != "pass":
        status = "🟡 Awaiting device verification"
    else:
        status = "🟢 Ready for Stable"
    return status, " · ".join(details)


def probe(reports, name):
    if reports is None:
        return None
    try:
        rows = health.read_report(reports / f"health-{name}/report.json")
        if any(row["failure"] for row in rows):
            return "failed"
        if not REQUIRED_HOMES.get(name, set()).issubset({row["provider"] for row in rows}):
            return "incomplete"
        return "pass"
    except ERRORS:
        return "missing"


def candidate(builds, name, entry, now, reports):
    folder = releases.relative_bundle(name, entry["version"])
    try:
        metadata = releases.verify(builds / folder, REPO, name, entry["version"])
        if metadata["plugin"] != entry:
            raise ValueError("Catalog mismatch")
    except ERRORS:
        return "🔴 Blocked", "Release integrity could not be verified"
    if metadata.get("fingerprint") != releases.fingerprint(ROOT, name):
        return "🟡 Gathering evidence", "Source differs from published Dev"
    stamp = releases.git(builds, "log", "-1", "--format=%ct", "--", str(folder))
    published = datetime.fromtimestamp(int(stamp), timezone.utc)
    rows = history(HISTORY, name, entry, published, now)
    status, detail = assess(rows, published, now, probe(reports, name))
    return status, "Signature and checksums verified · " + detail


def report(builds, now, reports=None, init=False):
    dev = releases.get_index(builds, REPO, "dev")
    stable = releases.get_index(builds, REPO, "stable")
    if init:
        HISTORY.mkdir(exist_ok=True)
        path = HISTORY / (now.astimezone(LA).date().isoformat() + ".json")
        with path.open("x", encoding="utf-8") as out:
            json.dump({name: template(entry) for name, entry in dev.items()}, out, indent=2)
            out.write("\n")
        print(path)
        return
    print("## Promotion readiness · anmdev → anm")
    print("\nAdvisory only. Each plugin and version requires explicit owner approval.\n")
    print("| Plugin | Dev | Stable | Assessment | Evidence and next checks |")
    print("|---|---|---|---|---|")
    for name in sorted(set(releases.discover(ROOT)) | set(dev) | set(stable)):
        old = stable.get(name, {}).get("version", "—")
        entry = dev.get(name)
        version = entry["version"] if entry else "—"
        if not entry:
            status, detail = "🟡 Gathering evidence", "Missing Dev entry"
        elif entry == stable.get(name):
            status, detail = "Already Stable", "No candidate"
        elif old != "—" and version <= old:
            status, detail = "🔴 Blocked", "Check version or catalog mismatch"
        else:
            try:
                status, detail = candidate(builds, name, entry, now, reports)
            except ERRORS:
                status, detail = "🟡 Gathering evidence", "Missing or invalid maintenance record or build history"
        print(f"| {name} | {version} | {old} | {status} | {detail} |")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--builds", type=Path, help="Full builds branch checkout (otherwise fetch)")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--init", action="store_true", help="Create today's unverified maintenance record")
    mode.add_argument("--nightly", type=Path, help="Nightly home reports before the 6am run")
    args = parser.parse_args()
    os.environ.setdefault("PLUGIN_SIGNING_CERT_SHA256", CERT)
    with (nullcontext(args.builds) if args.builds else releases.builds_checkout(ROOT)) as checkout:
        report(checkout, datetime.now(timezone.utc), args.nightly, args.init)
