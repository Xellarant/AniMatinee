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
        self.assertIn("Gathering", assess(before + timedelta(minutes=1))[0])
        rows[self.day] = dict(r.template(self.entry), evidence="Cloud executor unavailable")
        status, details = assess(before)
        self.assertIn("Gathering", status)
        self.assertIn("0/3 days", details)

        # Prior device confirmation survives, but three new days are needed.
        for offset in range(1, 4):
            rows[self.day + timedelta(days=offset)] = dict(self.good, google_tv="unknown")
            status, details = assess(before + timedelta(days=offset))
            self.assertIn(f"{offset}/3 days", details)
            self.assertIn("Ready" if offset == 3 else "Gathering", status)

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
