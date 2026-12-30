"""Discover merged modules and reconcile their live getMainPage results with GitHub issues."""

import argparse
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

from releases import discover as modules

# Independent minimum inventory from docs/feature-regressions.md.
REQUIRED_HOMES = {
    "AniWave": {"AniWave"},
    "Cineverse": {"RetroCrush", "Midnight Pulp"},
    "PlutoTV": {"Pluto TV"},
}


def missing_homes(module, rows):
    return REQUIRED_HOMES.get(module, set()) - {row["provider"] for row in rows}


def issue_marker(module, provider):
    key = hashlib.sha256(f"{module}\0{provider}".encode()).hexdigest()
    return f"<!-- animatinee-provider-health:{key} -->"


class Issues:
    def __init__(self, repository):
        self.path = f"repos/{repository}/issues"

    def open_incidents(self):
        output = subprocess.check_output([
            "gh", "api", "--paginate", "--slurp", f"{self.path}?state=open&per_page=100"
        ], text=True)
        incidents = {}
        for page in json.loads(output):
            for issue in page:
                if "pull_request" in issue or issue["user"]["login"] != "github-actions[bot]":
                    continue
                first_line = (issue["body"] or "").split("\n", 1)[0]
                if re.fullmatch(r"<!-- animatinee-provider-health:[a-f0-9]{64} -->", first_line):
                    incidents[first_line] = issue
        return incidents

    def write(self, method, path, payload):
        subprocess.run(
            ["gh", "api", "--silent", "--method", method, path, "--input", "-"],
            input=json.dumps(payload), text=True, check=True,
        )

    def open(self, title, body):
        self.write("POST", self.path, {"title": title, "body": body})

    def resolve(self, issue, run_url):
        self.write("PATCH", f"{self.path}/{issue['number']}", {
            "state": "closed", "state_reason": "completed",
            "body": f"{issue['body']}\n\nHome page recovered in [this check]({run_url}).",
        })


def read_report(path):
    rows = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(rows, list) or not rows:
        raise ValueError("Missing provider results")
    names = set()
    for row in rows:
        name = row["provider"]
        reason = row["failure"]
        if not isinstance(name, str) or not name.strip() or name in names:
            raise ValueError("Invalid or duplicate provider name")
        if reason is not None and (not isinstance(reason, str) or not reason.strip()):
            raise ValueError("Invalid failure reason")
        names.add(name)
    return rows


def reconcile(root, reports, issues, run_url):
    open_incidents = issues.open_incidents()
    failures = 0
    for module in modules(root):
        try:
            rows = read_report(reports / f"health-{module}" / "report.json")
        except (OSError, ValueError, TypeError, KeyError) as error:
            print(f"{module}: no usable probe report ({type(error).__name__}); check workflow logs.")
            failures += 1
            continue

        # Missing evidence alone cannot open or close an incident.
        # Keep reconciling explicit results for the other providers.
        missing = missing_homes(module, rows)
        if missing:
            print(f"{module}: missing home results for {', '.join(sorted(missing))}")
            failures += 1

        for row in rows:
            name, reason = row["provider"], row["failure"]
            marker = issue_marker(module, name)
            existing = open_incidents.get(marker)
            if reason:
                failures += 1
                print(f"{module} / {name}: {reason}")
                if not existing:
                    issues.open(f"[Provider health] {module} / {name}", "\n\n".join([
                        marker, f"The nightly check for **{name}** in `{module}` failed.",
                        reason, f"[Workflow run]({run_url})",
                    ]))
            else:
                print(f"{module} / {name}: healthy")
                if existing:
                    issues.resolve(existing, run_url)
    return failures


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("discover", "reconcile"))
    parser.add_argument("--reports", type=Path, default=Path("reports"))
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    if args.operation == "discover":
        print(json.dumps(modules(root), separators=(",", ":")))
        return 0
    repository = os.environ["GITHUB_REPOSITORY"]
    run_url = f"{os.environ['GITHUB_SERVER_URL']}/{repository}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
    return int(reconcile(root, args.reports, Issues(repository), run_url) > 0)


if __name__ == "__main__":
    raise SystemExit(main())
