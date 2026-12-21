import contextlib
import io
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_references import anchors, audit, main


class ReferenceTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def write(self, name, text):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        return path

    def check(self, text):
        self.write("README.md", text)
        return audit(self.root, [Path("README.md")])

    def test_existing_files_headings_and_same_document_fragments(self):
        self.write("docs/guide.md", "# Guide\n## Usage\n")
        result = self.check("# Home\n[guide](docs/guide.md#usage) [top](#home)")
        self.assertEqual([], result.problems)
        self.assertEqual(2, result.local)

    def test_a_removed_file_or_renamed_heading_is_a_regression(self):
        self.write("guide.md", "# New title\n")
        result = self.check("[file](missing.md)\n[heading](guide.md#old-title)")
        self.assertEqual(2, len(result.problems))
        self.assertIn("Missing target", result.problems[0][2])
        self.assertEqual(2, result.problems[1][1])
        self.assertIn("Missing Markdown anchor", result.problems[1][2])

    def test_inline_images_titles_spaces_parentheses_and_escapes(self):
        self.write("docs/a (b).md", "# Fine\n")
        self.write("cover.png", "fixture")
        result = self.check('![cover](cover.png) [angle](<docs/a (b).md#fine> "A title") '
                            '[encoded](docs/a%20(b).md#fine) [escaped](docs/a%20\\(b\\).md#fine)')
        self.assertEqual([], result.problems)
        self.assertEqual(4, result.local)

    def test_reference_styles_and_undefined_labels(self):
        self.write("guide.md", "# Guide\n")
        result = self.check('[Read][Guide] [Guide][] [Guide]\n\n[Guide]: guide.md#guide "Title"\n[Missing][absent]')
        self.assertEqual(1, len(result.problems))
        self.assertIn("Undefined reference label [absent]", result.problems[0][2])

    def test_examples_comments_code_fences_and_inline_code_are_ignored(self):
        text = '<!-- [example](missing.md) -->\n```md\n[x](missing.md)\n```\n' \
               '~~~\n[x](missing.md)\n~~~\n    [x](missing.md)\n' \
               '`[x](missing.md)` and ``[x](missing.md)`` and \\[x](missing.md)\n'
        result = self.check(text)
        self.assertEqual([], result.problems)
        self.assertEqual(0, result.local)

    def test_unicode_duplicate_and_explicit_anchors(self):
        text = '# Café & tea\n## Repeat\n## Repeat\n## Repeat-1\n<a id="custom"></a>\n'
        self.assertTrue({"café--tea", "repeat", "repeat-1", "repeat-1-1", "custom"}.issubset(anchors(text)))
        self.write("guide.md", text)
        result = self.check('[unicode](guide.md#caf%C3%A9--tea) [duplicate](guide.md#repeat-1) [custom](guide.md#custom)')
        self.assertEqual([], result.problems)

    def test_setext_and_inline_formatting_in_headings(self):
        self.assertTrue({"setup", "run-check", "a-heading"}.issubset(anchors('Setup\n=====\n## Run `check`\n## A **heading**\n')))

    def test_source_line_ranges_and_repository_boundary(self):
        self.write("sample.kt", "one\ntwo\nthree\n")
        result = self.check('[ok](sample.kt#L1-L3) [bad](sample.kt#L2-L9) [escape](../outside.md)')
        self.assertEqual(2, len(result.problems))
        self.assertIn("outside target", result.problems[0][2])
        self.assertIn("leaves repository", result.problems[1][2])

    def test_external_uris_are_not_network_requests(self):
        result = self.check('[web](https://invalid.example/missing) [mail](mailto:example@example.com) [app](plugin://example)')
        self.assertEqual(3, result.external)
        self.assertEqual([], result.problems)

    def test_angle_paths_and_quoted_titles_do_not_balance_their_parentheses(self):
        self.write("draft (one.md", "# Draft\n")
        result = self.check('[draft](<draft (one.md#draft> "Title ) (")\n[missing](absent.md "Unbalanced ( title")')
        self.assertEqual(1, len(result.problems))
        self.assertIn("Missing target: absent.md", result.problems[0][2])

    def test_html_like_code_and_prose_cannot_create_fake_anchors(self):
        self.write("guide.md", 'The property is id="fake" and `<a id="fake-code"></a>`.\n<a name="real"></a>')
        result = self.check('[a](guide.md#fake) [b](guide.md#fake-code) [c](guide.md#real)')
        self.assertEqual(2, len(result.problems))

    def test_missing_and_outside_source_documents_report_errors(self):
        result = audit(self.root, [Path("absent.md"), Path("../outside.md")])
        self.assertEqual(2, len(result.problems))
        self.assertIn("Cannot read document", result.problems[0][2])
        self.assertIn("leaves repository", result.problems[1][2])

    def test_nonmarkdown_fragments_are_reported_as_unchecked(self):
        self.write("document.pdf", "fixture")
        result = self.check('[page](document.pdf#page=2)')
        self.assertEqual(1, result.unchecked_anchors)
        self.assertEqual([], result.problems)

    def test_binary_line_references_are_not_silently_accepted(self):
        (self.root / "binary.dat").write_bytes(b"\xff\xfe")
        result = self.check('[line](binary.dat#L1)')
        self.assertEqual(1, len(result.problems))
        self.assertIn("binary file", result.problems[0][2])

    def test_cli_returns_failure_for_broken_reference_and_success_when_repaired(self):
        self.write("README.md", "[guide](guide.md#usage)")
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertEqual(1, main(["--root", str(self.root), "README.md"]))
            self.write("guide.md", "# Guide\n## Usage\n")
            self.assertEqual(0, main(["--root", str(self.root), "README.md"]))
        self.assertIn("README.md:1: Missing target", output.getvalue())

    def test_default_git_discovery_handles_unicode_paths_and_utf8_bom(self):
        subprocess.run(["git", "init", "--quiet", str(self.root)], check=True)
        self.write("README.md", "[guide](café.md#résumé)")
        (self.root / "café.md").write_bytes(b"\xef\xbb\xbf" + "# Résumé\n".encode("utf-8"))
        subprocess.run(["git", "-C", str(self.root), "add", "--", "README.md", "café.md"], check=True)
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, main(["--root", str(self.root)]))


if __name__ == "__main__":
    unittest.main()
