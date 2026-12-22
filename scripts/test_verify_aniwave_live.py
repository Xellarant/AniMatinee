from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from verify_aniwave_live import PACKAGE, REQUIRED, verify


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
        self.assertEqual(sum(item["required_passed"] for item in result.values()), 13)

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
        self.assertEqual(verify(self.directory)["AniWaveCatalogLiveTest"]["total_passed"], 8)


if __name__ == "__main__":
    unittest.main()
