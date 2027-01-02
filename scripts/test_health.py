import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout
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

    def test_partial_brand_report_fails_without_inventing_an_incident(self):
        self.module("Cineverse")
        for present, missing in [("RetroCrush", "Midnight Pulp"), ("Midnight Pulp", "RetroCrush")]:
            with self.subTest(present=present):
                self.report("Cineverse", [
                    {"provider": present, "failure": None},
                    {"provider": "New brand", "failure": None},
                ])
                # Exercise both an existing incident and a missing provider with no prior issue.
                if missing == "Midnight Pulp":
                    self.issues.open_incidents.return_value = {issue_marker("Cineverse", missing): {"number": 1}}
                else:
                    self.issues.open_incidents.return_value = {}
                with redirect_stdout(io.StringIO()) as output:
                    self.assertEqual(1, self.run_report())
                self.assertIn("Missing providers: " + missing, output.getvalue())
                self.issues.open.assert_not_called()
                self.issues.resolve.assert_not_called()

    def test_missing_provider_does_not_hide_reported_failure_or_other_module_recovery(self):
        self.module("Cineverse")
        self.module("PlutoTV")
        self.report("Cineverse", [{"provider": "RetroCrush", "failure": "Timed out"}])
        self.report("PlutoTV", [{"provider": "Pluto TV", "failure": None}])
        recovered = {"number": 4}
        self.issues.open_incidents.return_value = {issue_marker("PlutoTV", "Pluto TV"): recovered}
        self.assertEqual(2, self.run_report())
        self.issues.open.assert_called_once()
        self.assertEqual(self.issues.open.call_args.args[0], "[Provider health] Cineverse / RetroCrush")
        self.issues.resolve.assert_called_once_with(recovered, self.run_url)

    def test_complete_inventory_allows_extra_providers(self):
        self.module("Cineverse")
        self.report("Cineverse", [{"provider": name, "failure": None}
                                  for name in ("Midnight Pulp", "New brand", "RetroCrush")])
        self.assertEqual(0, self.run_report())
        self.issues.open.assert_not_called()
        self.issues.resolve.assert_not_called()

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
