# Local documentation reference checks

Run `python scripts/check_references.py` from the checkout. The default scan uses Git's tracked `.md` and `.markdown` files, including repository templates. Build CI runs the same command before the plugin build/signing smoke check. It needs Python 3.10 or later and Git, and performs no HTTP requests.

The guard checks:

- Repository-relative file and directory destinations, including images and percent-encoded paths.
- Markdown heading anchors, duplicate-heading suffixes and explicit HTML `id` / anchor `name` values.
- Inline links, reference-style definitions/usages, collapsed references and undefined explicit labels.
- GitHub-style source-line fragments such as `#L1-L3`.
- References that leave the repository, unreadable documents and invalid binary line targets.

Fenced/indented code, inline code and HTML comments are ignored, so examples do not become false broken links. Link titles, angle-bracket paths, parentheses, Unicode filenames and UTF-8 BOM documents have regression coverage. Findings include the source file and line, and cause a nonzero exit status. The tests also demonstrate failure for a removed file/renamed heading, followed by success when the reference is repaired.

For a focused working-tree check, pass paths explicitly:

```sh
python scripts/check_references.py README.md docs/reference-checks.md
python -m unittest discover -s scripts -p test_check_references.py
```

The parser supports the common Markdown forms used in this repository; it is not a full CommonMark renderer. HTTP(S) and other URI schemes are counted but excluded from offline validation. Non-Markdown fragments other than supported line references are counted as unchecked. Relative references to generated/untracked files may pass locally but will fail in CI if their targets are absent from the committed checkout.

External documentation, install descriptors, provider endpoints and playback delivery still need the bounded live checks described in the [feature contracts](feature-regressions.md) and [AniWave verification notes](aniwave-domain-checks.md). A local reference pass does not establish remote availability, authorization or device playback.
