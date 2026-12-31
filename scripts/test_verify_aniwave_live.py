from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from verify_aniwave_live import PACKAGE, REQUIRED, verify


# Keep the established minimum independent of the validator's fixture generator.
# Additional checks are welcome, but swapping a required case must fail CI.
BASELINE = {
    "AniWaveCatalogLiveTest": {
        "blueBoxHasItsTitleDescription", "aristocratSeasonThreeHasItsTitleDescription",
        "fullClearingHasItsTitleDescription", "ecchiShelfReturnsTitles",
        "eroticaShelfReturnsTitles", "genreFiltersReturnDifferentLists",
        "homeWidgetsReturnTitledItems", "aniListIdSearchFindsDeathNote",
        "ghostEpisodeOneDubListingHonorsLiveAudioFlag", "dubShelfExcludesExplicitZeroDubCounts",
    },
    "AniWaveLivePlaybackTest": {
        "bookmarkReachesMediaAndCaptions[stream title / One Piece 1 sub]",
        "bookmarkReachesMediaAndCaptions[stream episode / One Piece 2 dub]",
        "bookmarkReachesMediaAndCaptions[stream native / One Piece 1 all servers]",
        "bookmarkReachesMediaAndCaptions[bz alias / One Piece 2 sub]",
        "bookmarkReachesMediaAndCaptions[classic / Death Note 1 sub]",
        "bookmarkReachesMediaAndCaptions[season / Solo Leveling 2 episode 1 dub]",
    },
    "AniWaveNetworkCheckTest": {"compareJvmRequests"},
}


class VerifyAniWaveLiveTest(unittest.TestCase):
    def setUp(self):
        self.workspace = tempfile.TemporaryDirectory()
        self.addCleanup(self.workspace.cleanup)
        self.directory = Path(self.workspace.name)
        for name, cases in REQUIRED.items():
            root = ET.Element("testsuite", name=PACKAGE + name, tests=str(len(cases)), failures="0", errors="0", skipped="0")
            for case in cases:
                ET.SubElement(root, "testcase", name=case)
            ET.ElementTree(root).write(self.path(name))

    def path(self, name="AniWaveCatalogLiveTest"):
        return self.directory / ("TEST-" + PACKAGE + name + ".xml")

    def change(self, action):
        tree = ET.parse(self.path())
        action(tree.getroot())
        tree.write(self.path())

    def test_complete_real_cases_pass(self):
        result = verify(self.directory)
        for name, cases in BASELINE.items():
            self.assertLessEqual(cases, REQUIRED[name])
            self.assertGreaterEqual(result[name]["required_passed"], len(cases))

    def test_same_count_substitution_cannot_replace_an_established_case(self):
        for name, cases in BASELINE.items():
            path = self.path(name)
            original = path.read_bytes()
            for case in sorted(cases):
                with self.subTest(suite=name, case=case):
                    root = ET.fromstring(original)
                    target = next(item for item in root.findall("testcase") if item.get("name") == case)
                    target.set("name", "unrelatedPassingCase")
                    ET.ElementTree(root).write(path)
                    with self.assertRaisesRegex(ValueError, "Missing or duplicated required cases"):
                        verify(self.directory)
            path.write_bytes(original)

    def test_zero_cases_cannot_pass_using_success_counters(self):
        self.change(lambda root: [root.remove(case) for case in list(root)])
        with self.assertRaises(ValueError):
            verify(self.directory)

    def test_missing_required_description_is_rejected(self):
        def remove(root):
            root.remove(next(case for case in root if case.get("name") == "fullClearingHasItsTitleDescription"))
            root.set("tests", str(len(root)))
        self.change(remove)
        with self.assertRaises(ValueError):
            verify(self.directory)

    def test_previous_matrix_without_home_widgets_is_rejected(self):
        def remove_widget(root):
            for case in root.findall("testcase"):
                if case.get("name") == "homeWidgetsReturnTitledItems":
                    root.remove(case)
            root.set("tests", str(len(root)))
        self.change(remove_widget)
        with self.assertRaisesRegex(ValueError, "Missing or duplicated required cases"):
            verify(self.directory)

    def test_incomplete_dub_availability_coverage_is_rejected(self):
        # Older 14- and 15-case runs can have internally consistent green counters.
        episode = "ghostEpisodeOneDubListingHonorsLiveAudioFlag"
        shelf = "dubShelfExcludesExplicitZeroDubCounts"
        original = self.path().read_bytes()
        for missing in ({episode}, {shelf}, {episode, shelf}):
            with self.subTest(missing=sorted(missing)):
                root = ET.fromstring(original)
                for case in root.findall("testcase"):
                    if case.get("name") in missing:
                        root.remove(case)
                root.set("tests", str(len(root.findall("testcase"))))
                ET.ElementTree(root).write(self.path())
                with self.assertRaisesRegex(ValueError, "Missing or duplicated required cases"):
                    verify(self.directory)

    def test_optional_ghost_case_cannot_replace_the_all_servers_bookmark(self):
        path = self.path("AniWaveLivePlaybackTest")
        original = path.read_bytes()
        target = "bookmarkReachesMediaAndCaptions[stream native / One Piece 1 all servers]"
        extra = "bookmarkReachesMediaAndCaptions[catalog fallback / Ghost Meets Gal 1 dub]"
        for include_extra in (False, True):
            with self.subTest(include_extra=include_extra):
                root = ET.fromstring(original)
                root.remove(next(case for case in root if case.get("name") == target))
                if include_extra:
                    ET.SubElement(root, "testcase", name=extra)
                root.set("tests", str(len(root.findall("testcase"))))
                ET.ElementTree(root).write(path)
                with self.assertRaisesRegex(ValueError, "Missing or duplicated required cases"):
                    verify(self.directory)

    def test_failure_error_and_skip_elements_cannot_hide_behind_zero_counters(self):
        for kind in ("failure", "error", "skipped"):
            with self.subTest(kind=kind):
                tree = ET.parse(self.path())
                case = tree.getroot().find("testcase")
                ET.SubElement(case, kind)
                tree.write(self.path())
                with self.assertRaises(ValueError):
                    verify(self.directory)
                case.remove(case.find(kind))
                tree.write(self.path())

    def test_duplicate_required_case_is_rejected(self):
        def duplicate(root):
            ET.SubElement(root, "testcase", name=root.find("testcase").get("name"))
            root.set("tests", str(len(root)))
        self.change(duplicate)
        with self.assertRaises(ValueError):
            verify(self.directory)

    def test_missing_suite_is_rejected(self):
        self.path("AniWaveNetworkCheckTest").unlink()
        with self.assertRaises(FileNotFoundError):
            verify(self.directory)

    def test_additional_passing_checks_remain_allowed(self):
        def add(root):
            ET.SubElement(root, "testcase", name="additionalCatalogGuard")
            root.set("tests", str(len(root)))
        self.change(add)
        self.assertEqual(verify(self.directory)["AniWaveCatalogLiveTest"]["total_passed"],
                         len(REQUIRED["AniWaveCatalogLiveTest"]) + 1)


if __name__ == "__main__":
    unittest.main()
