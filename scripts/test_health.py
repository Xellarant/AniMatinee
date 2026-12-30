import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from health import Issues, issue_marker, modules, reconcile


class HealthTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.reports = self.root / "results"
        self.issues = Mock()
        self.issues.open_incidents.return_value = {}
        self.run_url = "https://github.com/example/AniMatinee/actions/runs/123"

    def module(self, name, *, directory="plugins"):
        folder = self.root / directory / name
        folder.mkdir(parents=True)
        (folder / "build.gradle.kts").touch()

    def report(self, module, rows):
        path = self.reports / f"health-{module}"
        path.mkdir(parents=True, exist_ok=True)
        (path / "report.json").write_text(json.dumps(rows), encoding="utf-8")

    def run_report(self):
        return reconcile(self.root, self.reports, self.issues, self.run_url)

    def test_empty_repo_ignores_ci_fixture(self):
        self.module("SmokeProvider", directory="tests/fixtures")
        self.assertEqual([], modules(self.root))

    def test_two_providers_in_one_plugin_have_independent_incidents(self):
        self.module("Example")
        self.report("Example", [
            {"provider": "Film", "failure": "Timed out"},
            {"provider": "TV", "failure": None},
        ])
        previous = {"number": 5, "body": issue_marker("Example", "TV")}
        self.issues.open_incidents.return_value = {issue_marker("Example", "TV"): previous}
        self.assertEqual(1, self.run_report())
        self.issues.resolve.assert_called_once_with(previous, self.run_url)
        title, body = self.issues.open.call_args.args
        self.assertEqual(title, "[Provider health] Example / Film")
        self.assertTrue(body.startswith(issue_marker("Example", "Film")))

    def test_partial_report_leaves_missing_provider_incident_alone(self):
        self.module("Cineverse")
        self.report("Cineverse", [{"provider": "RetroCrush", "failure": None}])
        recovered = {"number": 4}
        self.issues.open_incidents.return_value = {
            issue_marker("Cineverse", "Midnight Pulp"): {"number": 3},
            issue_marker("Cineverse", "RetroCrush"): recovered,
        }
        with patch("builtins.print") as output:
            self.assertEqual(1, self.run_report())
            output.assert_any_call("Cineverse: missing home results for Midnight Pulp")
        self.issues.open.assert_not_called()
        self.issues.resolve.assert_called_once_with(recovered, self.run_url)

    def test_same_count_substitution_cannot_cover_missing_provider(self):
        self.module("Cineverse")
        self.report("Cineverse", [
            {"provider": "Midnight Pulp", "failure": None},
            {"provider": "Other brand", "failure": None},
        ])
        self.assertEqual(1, self.run_report())
        self.issues.open.assert_not_called()
        self.issues.resolve.assert_not_called()

    def test_additional_providers_are_allowed_and_their_failures_still_count(self):
        self.module("Cineverse")
        rows = [{"provider": name, "failure": None}
                for name in ("Midnight Pulp", "RetroCrush", "New brand")]
        self.report("Cineverse", rows)
        self.assertEqual(0, self.run_report())
        self.issues.open.assert_not_called()
        rows[-1]["failure"] = "Timed out"
        self.report("Cineverse", rows)
        self.assertEqual(1, self.run_report())
        self.issues.open.assert_called_once()
        self.assertEqual(self.issues.open.call_args.args[0], "[Provider health] Cineverse / New brand")

    def test_repeat_failure_does_not_create_or_close_issue(self):
        self.module("Example")
        self.report("Example", [{"provider": "TV", "failure": "Timed out"}])
        marker = issue_marker("Example", "TV")
        self.issues.open_incidents.return_value = {marker: {"number": 3, "body": marker}}
        self.assertEqual(1, self.run_report())
        self.issues.open.assert_not_called()
        self.issues.resolve.assert_not_called()

    def test_only_bot_owned_issues_with_exact_marker_are_managed(self):
        marker = issue_marker("Example", "TV")
        bot_issue = {"number": 6, "user": {"login": "github-actions[bot]"}, "body": marker + "\n\nDetails"}
        payload = [
            [bot_issue, dict(bot_issue, body="Quoted marker\n" + marker)],
            [dict(bot_issue, number=7, user={"login": "contributor"}), dict(bot_issue, pull_request={})],
        ]
        with patch("health.subprocess.check_output", return_value=json.dumps(payload)):
            self.assertEqual(Issues("example/AniMatinee").open_incidents(), {marker: bot_issue})

    def test_missing_report_does_not_suppress_other_results_or_close_open_issue(self):
        self.module("NoReport")
        self.module("Works")
        self.report("Works", [{"provider": "B", "failure": None}])
        missing = {"number": 3}
        healthy = {"number": 4}
        self.issues.open_incidents.return_value = {
            issue_marker("NoReport", "A"): missing, issue_marker("Works", "B"): healthy,
        }
        self.assertEqual(1, self.run_report())
        self.issues.resolve.assert_called_once_with(healthy, self.run_url)


if __name__ == "__main__":
    unittest.main()
