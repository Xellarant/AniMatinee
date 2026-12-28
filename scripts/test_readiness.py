import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import patch

import readiness as r


class ReadinessTest(unittest.TestCase):
    def setUp(self):
        self.now = datetime(2026, 3, 10, 16, tzinfo=timezone.utc)
        self.day = self.now.astimezone(r.LA).date()
        self.entry = dict(version=42, fileHash="sha256-example")
        self.good = dict(r.template(self.entry), **dict.fromkeys(r.CHECKS, "pass"))
        self.good.update(google_tv="pass", evidence="fixture")
        self.rows = {self.day - timedelta(days=i): self.good.copy() for i in range(3)}

    def status(self, hours=72, nightly=None):
        return r.assess(self.rows, self.now - timedelta(hours=hours), self.now, nightly)[0]

    def test_nightly_requires_each_established_provider_in_its_own_module(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def probe(module, *providers):
                path = root / f"health-{module}" / "report.json"
                path.parent.mkdir(exist_ok=True)
                path.write_text(json.dumps([dict(provider=name, failure=None) for name in providers]))
                return r.probe(root, module)

            for providers in [("RetroCrush",), ("Midnight Pulp",), ("RetroCrush", "AniWave")]:
                with self.subTest(providers=providers):
                    result = probe("Cineverse", *providers)
                    self.assertEqual(result, "incomplete")
                    self.assertIn("Gathering", self.status(nightly=result))
            self.assertEqual(probe("AniWave", "Pluto TV"), "incomplete")
            self.assertEqual(probe("PlutoTV", "AniWave"), "incomplete")
            self.assertEqual(probe("Cineverse", "Midnight Pulp", "RetroCrush", "New brand"), "pass")
            self.assertEqual(probe("AniWave", "AniWave"), "pass")
            self.assertEqual(probe("PlutoTV", "Pluto TV"), "pass")
            self.assertIsNone(r.probe(None, "Cineverse"))

    def test_nightly_cutoff_does_not_hide_a_blocked_maintenance_day(self):
        # At 05:59 local time the nightly summary may still use yesterday's
        # results, but only while today's maintenance record is absent.
        before = datetime(2026, 3, 10, 5, 59, tzinfo=r.LA).astimezone(timezone.utc)
        published = before - timedelta(days=10)
        rows = {self.day - timedelta(days=i): self.good.copy() for i in range(1, 4)}

        def assess(when):
            return r.assess(rows, published, when, nightly="pass")

        self.assertIn("Ready", assess(before)[0])
        status, details = assess(before + timedelta(minutes=1))
        self.assertIn("Gathering", status)
        self.assertIn("3/3 days (paused)", details)
        rows[self.day] = dict(r.template(self.entry), evidence="Cloud executor unavailable")
        status, details = assess(before)
        self.assertIn("Gathering", status)
        self.assertIn("3/3 days (paused)", details)
        self.assertIn("Google TV pass", details)

        # A complete current day lifts the pause without losing device evidence.
        rows[self.day + timedelta(days=1)] = dict(self.good, google_tv="unknown")
        status, details = assess(before + timedelta(days=1))
        self.assertIn("Ready", status)
        self.assertIn("3/3 days", details)
        self.assertNotIn("paused", details)

    def test_partial_and_missing_dates_pause_then_resume_without_extra_credit(self):
        published = self.now - timedelta(days=10)
        partial = dict(r.template(self.entry), home="pass", evidence="Only home probes ran")
        rows = {self.day - timedelta(days=4): self.good, self.day - timedelta(days=3): self.good,
                self.day - timedelta(days=2): partial, self.day: partial}
        status, details = r.assess(rows, published, self.now, nightly="pass")
        self.assertIn("Gathering", status)
        self.assertIn("240h/72h", details)
        self.assertIn("2/3 days (paused)", details)
        self.assertIn("playback", details)
        # Completing the same day's record earns one day, even across a missing date.
        rows[self.day] = dict(self.good, google_tv="unknown")
        status, details = r.assess(rows, published, self.now)
        self.assertIn("Ready", status)
        self.assertIn("3/3 days", details)

    def test_confirmed_failure_wins_over_unknowns_and_resets_earned_days(self):
        published = self.now - timedelta(days=10)
        for key in (*r.CHECKS, "google_tv"):
            with self.subTest(key=key):
                rows = self.rows.copy()
                checks = self.good if key == "google_tv" else r.template(self.entry)
                rows[self.day] = dict(checks, evidence="Confirmed failure", **{key: "fail"})
                status, details = r.assess(rows, published, self.now)
                self.assertIn("Blocked", status)
                self.assertIn("0/3 days", details)
                self.assertTrue(details.startswith("0h/72h"), details)
                rows[self.day + timedelta(days=1)] = dict(r.template(self.entry), evidence="No executor")
                status, details = r.assess(rows, published, self.now + timedelta(days=1))
                self.assertIn("Blocked", status)
                self.assertIn("failed " + key, details)
                rows[self.day + timedelta(days=2)] = self.good
                status, details = r.assess(rows, published, self.now + timedelta(days=2))
                self.assertIn("Gathering", status)
                self.assertIn("1/3 days", details)
                self.assertTrue(details.startswith("33h/72h"), details)

    def test_new_version_or_hash_starts_without_previous_days_or_device_evidence(self):
        published = self.now - timedelta(days=10)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for offset in (1, 2, 3):
                day = self.day - timedelta(days=offset)
                (root / f"{day}.json").write_text(json.dumps({"Example": self.good}))
            for change in ({"version": 43}, {"fileHash": "sha256-new"}):
                with self.subTest(change=change):
                    entry = dict(self.entry, **change)
                    current = dict(self.good, google_tv="unknown", **change)
                    (root / f"{self.day}.json").write_text(json.dumps({"Example": current}))
                    rows = r.history(root, "Example", entry, published, self.now)
                    status, details = r.assess(rows, published, self.now)
                    self.assertIn("Gathering", status)
                    self.assertIn("1/3 days", details)
                    self.assertIn("Google TV unknown", details)

    def test_elapsed_hours_missing_dates_and_nightly(self):
        self.assertIn("Ready", self.status())
        self.assertIn("Gathering", self.status(71.99))
        self.assertIn("Gathering", self.status(nightly="failed"))
        self.assertIn("Gathering", self.status(nightly="missing"))
        self.rows.pop(self.day - timedelta(days=1))
        self.assertIn("Gathering", self.status(120))

    def test_device_carries_forward_but_unknown_cannot_clear_failure(self):
        for row in self.rows.values():
            row["google_tv"] = "unknown"
        self.assertIn("Awaiting device", self.status())
        first = self.rows[self.day - timedelta(days=2)]
        first["google_tv"] = "pass"
        self.assertIn("Ready", self.status())
        first["google_tv"] = "fail"
        self.assertIn("Blocked", self.status())

    def test_regression_and_new_observation_window(self):
        self.rows[self.day]["regressions"] = "fail"
        self.assertIn("Blocked by regression", self.status())
        self.rows[self.day]["regressions"] = "pass"
        self.rows[self.day - timedelta(days=3)] = dict(self.good, playback="fail")
        self.assertIn("Gathering", self.status(200))
        self.rows[self.day]["metadata"] = "unknown"
        self.assertIn("Gathering", self.status(200))

    def test_only_exact_package_counts_and_init_never_overwrites(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(r, "HISTORY", Path(directory)), \
                patch.object(r.releases, "get_index", return_value={"Example": self.entry}), redirect_stdout(io.StringIO()):
            r.report(None, self.now, init=True)
            with self.assertRaises(FileExistsError):
                r.report(None, self.now, init=True)
            path = next(Path(directory).glob("*.json"))
            def load():
                return r.history(Path(directory), "Example", self.entry, self.now - timedelta(days=5), self.now)
            with self.assertRaises(ValueError):
                load()
            for changes in ({"fileHash": "other"}, {"version": 41}):
                path.write_text(json.dumps({"Example": dict(self.good, **changes)}))
                self.assertEqual(load(), {})
            path.write_text(json.dumps({"Example": self.good}))
            self.assertEqual(load(), {self.day: self.good})

    def test_invalid_signature_blocks_only_affected_candidate(self):
        catalog = {"Bad": self.entry, "Good": self.entry, "Same": self.entry}
        with patch.object(r.releases, "get_index", side_effect=[catalog, {"Same": self.entry}]), \
                patch.object(r.releases, "discover", return_value=[]), \
                patch.object(r.releases, "verify", side_effect=[ValueError(), {"plugin": self.entry, "fingerprint": "ok"}]), \
                patch.object(r.releases, "fingerprint", return_value="ok"), \
                patch.object(r.releases, "git", return_value="1"), patch.object(r, "history", return_value=self.rows), \
                patch.object(r.releases, "promote") as promote, redirect_stdout(io.StringIO()) as out:
            r.report(Path("."), self.now)
            promote.assert_not_called()
        self.assertIn("Bad | 42 | — | 🔴 Blocked", out.getvalue())
        self.assertIn("Good | 42 | — | 🟢 Ready", out.getvalue())
        self.assertIn("Same | 42 | 42 | Already Stable", out.getvalue())
