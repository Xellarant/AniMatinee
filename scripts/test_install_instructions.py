"""Keep Google TV installation instructions aligned with each release channel."""

import json
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[1]
BASE = "https://raw.githubusercontent.com/Xellarant/AniMatinee/builds/"


class InstallInstructionsTest(unittest.TestCase):
    def test_channel_shortcodes_and_links_match_the_intended_catalog(self):
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        install = readme.split("## Install", 1)[1].split("\n## ", 1)[0]
        for name, code, prefix in (("Stable", "anm", ""), ("Dev", "anmdev", "dev/")):
            with self.subTest(channel=name):
                rows = [line.strip("| ").split("|") for line in install.splitlines()
                        if re.match(r"^\|\s*" + name + r"\b", line)]
                self.assertEqual(len(rows), 1)
                _, shortcode, link = (cell.strip() for cell in rows[0])
                self.assertEqual(shortcode, f"`{code}`")
                self.assertRegex(link, r"^\[[^\]]+\]\(" + re.escape(BASE + prefix + "repo.json") + r"\)$")
                path = ROOT / prefix / "repo.json"
                descriptor = json.loads(path.read_text(encoding="utf-8"))
                self.assertEqual(descriptor["shortCode"], code)
                self.assertEqual(descriptor["pluginLists"], [BASE + prefix + "plugins.json"])
