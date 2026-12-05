import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import releases as r
from release_smoke import LocalReleases, export_fixture, signing_environment


REPO = "example/AniMatinee"


def candidate(root, version, names):
    source = f"{version:040x}"
    root.mkdir()
    r.write_json(root / "plan.json", {"version": version, "source": source, "modules": names})
    for name in names:
        folder = root / name
        folder.mkdir()
        filename = name + ".cs3"
        binary = folder / filename
        with zipfile.ZipFile(binary, "w") as archive:
            archive.writestr("manifest.json", f'{{"version":{version},"name":"{name}"}}')
            archive.writestr("classes.dex", b"dex\nunit fixture")
        entry = {"url": r.raw_url(REPO, r.relative_bundle(name, version) / filename),
                 "name": name, "internalName": name, "version": version, "language": "en", "tvTypes": ["Anime"],
                 "fileHash": "sha256-" + r.digest(binary), "fileSize": binary.stat().st_size}
        r.write_json(folder / "build.json", {"plugin": entry, "repository": REPO, "source": source,
                                            "fingerprint": f"{name}-{version}"})
    return source


class ReleaseTests(unittest.TestCase):
    def test_bootstrap_has_two_empty_channels_without_signing_secrets(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            inputs = root / "inputs"
            source = candidate(inputs, 1, [])
            r.publish(root / "builds", inputs, REPO, 1, source, LocalReleases(root / "releases"))
            for name, code in [("stable", "anm"), ("dev", "anmdev")]:
                self.assertEqual({}, r.get_index(root / "builds", REPO, name))
                folder = root / "builds" / r.CHANNELS[name][0]
                self.assertEqual(r.read_json(folder / "repo.json")["shortCode"], code)
                self.assertEqual([], r.read_json(folder / "plugins.json"))

    def test_rejects_inherited_template_catalogue(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            r.write_json(folder / "plugins.json", [{"internalName": "ExampleProvider"}])
            with self.assertRaises((OSError, ValueError)):
                r.get_index(folder, REPO, "stable")

    def test_fixture_cannot_be_published_by_github_adapter(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = candidate(root / "inputs", 3, ["SmokeProvider"])
            with self.assertRaisesRegex(ValueError, "fixture"):
                r.publish(root / "builds", root / "inputs", REPO, 3, source, r.GitHubReleases(REPO))

    def test_fixture_export_contains_only_the_promoted_binary_and_checksum(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            builds, output = root / "builds", root / "export"
            source = candidate(root / "inputs", 17, ["SmokeProvider"])
            with patch.dict(os.environ, signing_environment(root)):
                r.publish(builds, root / "inputs", REPO, 17, source, LocalReleases(root / "assets"))
                with self.assertRaisesRegex(ValueError, "promoted"):
                    export_fixture(builds, REPO, 17, output)
                self.assertFalse(output.exists())
                r.promote(builds, REPO, "all-latest")
                export_fixture(builds, REPO, 17, output)
            self.assertEqual({"SmokeProvider.cs3", "SmokeProvider.cs3.sha256"}, {f.name for f in output.iterdir()})
            binary = output / "SmokeProvider.cs3"
            self.assertEqual((root / "inputs/SmokeProvider/SmokeProvider.cs3").read_bytes(), binary.read_bytes())
            self.assertEqual(f"{r.digest(binary)}  {binary.name}\n", (output / "SmokeProvider.cs3.sha256").read_text())

    def test_bootstrap_publishes_only_empty_indices_to_local_git(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "source"
            r.run("git", "init", "-qb", "master", source)
            (source / "README.md").write_text("Source branch only")
            r.git(source, "add", "README.md")
            r.git(source, "-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "-qm", "Initial source")
            sha = r.git(source, "rev-parse", "HEAD")
            r.write_json(root / "plan.json", {"source": sha, "version": 1, "modules": []})
            with patch.object(r, "fetch_builds", return_value=None), r.builds_checkout(source) as builds:
                r.publish(builds, root, REPO, 1, sha, LocalReleases(root / "assets"))
                commit = r.commit_builds(builds, "Bootstrap")
                self.assertIsNotNone(commit)
            with patch.object(r, "fetch_builds", return_value=commit), r.builds_checkout(source) as builds:
                self.assertEqual({"repo.json", "plugins.json", "dev/repo.json", "dev/plugins.json"},
                                 set(r.git(builds, "ls-files").splitlines()))
                self.assertEqual("1", r.git(builds, "rev-list", "--count", "HEAD"))

    def test_unsafe_identity_or_versions_rejected(self):
        for name, version in [("../wrong", 2), ("", 1), ("Alpha", -1), ("Alpha", True), ("Alpha", 2**31)]:
            with self.subTest(name=name, version=version), self.assertRaises(ValueError):
                r.relative_bundle(name, version)

    def test_only_binary_inputs_change_a_module_fingerprint(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.run("git", "init", "-q", root)
            files = ["plugins/A/A.kt", "plugins/B/B.kt", "plugins/A/README.md", ".github/workflows/promote.yml",
                     "settings.gradle.kts", "scripts/prepare_sdk.py"]
            for file in files:
                (root / file).parent.mkdir(parents=True, exist_ok=True)
                (root / file).write_text("first")
            r.git(root, "add", "--all")
            previous = r.fingerprint(root, "A")
            for path in files[1:4]:
                (root / path).write_text("other")
            self.assertEqual(previous, r.fingerprint(root, "A"))
            (root / "scripts/prepare_sdk.py").write_text("new dependency")
            self.assertNotEqual(previous, r.fingerprint(root, "A"))

    def test_shared_and_module_test_changes_run_without_releasing_other_plugins(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.run("git", "init", "-q", root)
            r.git(root, "config", "user.name", "Test")
            r.git(root, "config", "user.email", "test@example.invalid")
            r.git(root, "commit", "--allow-empty", "-qm", "Base")
            base = r.git(root, "rev-parse", "HEAD")
            event = root / ".git/event.json"
            r.write_json(event, {"before": base})
            with patch.dict(os.environ, {"GITHUB_EVENT_PATH": str(event)}):
                fingerprint = r.fingerprint(root, "A")
                for path, expected in [("plugins/A/src/test/Test.kt", {"A"}), ("tests/contract/Rules.kt", {"A", "B"})]:
                    (root / path).parent.mkdir(parents=True)
                    (root / path).write_text("test")
                    r.git(root, "add", path)
                    r.git(root, "commit", "-qm", "Test change")
                    self.assertEqual(expected, r.tests_affected_by_event(root, ["A", "B"]))
                    self.assertEqual(fingerprint, r.fingerprint(root, "A"))

    def test_signing_replay_scoped_promotion_and_tamper_detection(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            builds, store = root / "builds", LocalReleases(root / "assets")
            with patch.dict(os.environ, signing_environment(root)):
                source = candidate(root / "one", 1, ["Alpha", "Beta"])
                r.publish(builds, root / "one", REPO, 1, source, store)
                r.promote(builds, REPO, "all-latest")
                source = candidate(root / "two", 2, ["Alpha"])
                r.publish(builds, root / "two", REPO, 2, source, store)
                r.publish(builds, root / "two", REPO, 2, source, store)
                r.promote(builds, REPO, "one-plugin", "Alpha", "Alpha-v2")
                stable = r.get_index(builds, REPO, "stable")
                self.assertEqual({"Alpha": 2, "Beta": 1}, {name: e["version"] for name, e in stable.items()})
                with self.assertRaisesRegex(ValueError, "downgrade"):
                    r.promote(builds, REPO, "one-plugin", "Alpha", "Alpha-v1")
                folder = builds / r.relative_bundle("Beta", 1)
                (folder / "Beta.cs3").write_bytes(b"tampered")
                before = (builds / "plugins.json").read_bytes()
                with self.assertRaisesRegex(ValueError, "checksums"):
                    r.promote(builds, REPO, "all-latest")
                self.assertEqual(before, (builds / "plugins.json").read_bytes())
                with patch.dict(os.environ, {"PLUGIN_SIGNING_CERT_SHA256": "00" * 32}):
                    with self.assertRaises(r.subprocess.CalledProcessError):
                        r.promote(builds, REPO, "one-plugin", "Alpha")


if __name__ == "__main__":
    unittest.main()
