"""Exercise the release pipeline in a disposable checkout with an ephemeral certificate."""
import argparse
import base64
import hashlib
import os
from pathlib import Path
import secrets
import shutil
import tempfile
from unittest.mock import patch

import releases as r


class LocalReleases:
    """Use local directories for the one external boundary, GitHub Release assets."""
    def __init__(self, directory):
        self.directory = directory

    def store(self, candidate, name, version, source, destination):
        store = self.directory / f"{name}-v{version}"
        if not store.exists():
            shutil.copytree(candidate, store)
        shutil.copytree(store, destination)
        return r.read_json(destination / "build.json")


def signing_environment(scratch):
    password = secrets.token_hex(20)
    env = dict(os.environ, TEST_STORE_PASSWORD=password)
    store = scratch / "ephemeral.p12"
    r.run("keytool", "-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048",
          "-validity", "1", "-storetype", "PKCS12", "-keystore", store, "-storepass:env", "TEST_STORE_PASSWORD",
          "-keypass:env", "TEST_STORE_PASSWORD", "-dname", "CN=Ephemeral CI Fixture", env=env)
    cert = r.run("keytool", "-exportcert", "-alias", "fixture", "-keystore", store,
                 "-storepass:env", "TEST_STORE_PASSWORD", env=env, capture_output=True).stdout
    return {"PLUGIN_KEYSTORE_B64": base64.b64encode(store.read_bytes()).decode(),
            "PLUGIN_KEYSTORE_PASSWORD": password, "PLUGIN_KEY_ALIAS": "fixture",
            "PLUGIN_SIGNING_CERT_SHA256": hashlib.sha256(cert).hexdigest()}


def export_fixture(builds, repo, version, destination):
    name = "SmokeProvider"
    folder = builds / r.relative_bundle(name, version)
    signed_entry = r.verify(folder, repo, name, version)["plugin"]
    if r.get_index(builds, repo, "stable").get(name) != signed_entry:
        raise ValueError("The signed fixture differs from the promoted Stable entry")
    filename = name + ".cs3"
    data = (folder / filename).read_bytes()
    checksum = hashlib.sha256(data).hexdigest()
    if signed_entry["fileHash"] != "sha256-" + checksum:
        raise ValueError("Fixture bytes changed during export")
    destination.mkdir(parents=True, exist_ok=True)
    (destination / filename).write_bytes(data)
    (destination / (filename + ".sha256")).write_bytes(f"{checksum}  {filename}\n".encode())


def smoke(scratch, artifacts=None):
    repo = "local/AniMatinee"
    original = Path(__file__).resolve().parent.parent
    checkout, remote = scratch / "source", scratch / "remote.git"
    r.run("git", "init", "--bare", remote)
    r.run("git", "clone", "--no-hardlinks", "--quiet", original, checkout)
    r.git(checkout, "remote", "set-url", "origin", str(remote))
    r.git(checkout, "rm", "-r", "--ignore-unmatch", "plugins")
    shutil.copytree(checkout / "tests/fixtures/SmokeProvider", checkout / "plugins/SmokeProvider")
    r.git(checkout, "add", "plugins/SmokeProvider")
    r.git(checkout, "-c", "user.name=Smoke", "-c", "user.email=smoke@example.invalid", "commit", "-qm", "Isolate fixture")
    source = r.git(checkout, "rev-parse", "HEAD")
    store = LocalReleases(scratch / "releases")
    candidates = scratch / "candidates"
    version = 17
    with patch.dict(os.environ, {**signing_environment(scratch), "GITHUB_REPOSITORY": repo}):
        with r.builds_checkout(checkout) as builds:
            health_report = scratch / "health"
            with patch.dict(os.environ, {"ANIMATINEE_HEALTH_DIR": str(health_report)}):
                r.build(checkout, builds, candidates, repo, version, source)
            assert r.read_json(health_report / "report.json") == [{"provider": "SmokeProvider", "failure": None}]
            r.publish(builds, candidates, repo, version, source, store)
            assert r.get_index(builds, repo, "stable") == {}
            r.publish_commit(builds, "Smoke Dev")
        with r.builds_checkout(checkout) as builds:
            release = r.relative_bundle("SmokeProvider", version)
            original_bytes = (builds / release / "SmokeProvider.cs3").read_bytes()
            for scope, plugin, tag in [("one-plugin", "SmokeProvider", "SmokeProvider-v17"), ("all-latest", "", "")]:
                r.promote(builds, repo, scope, plugin, tag)
                assert r.get_index(builds, repo, "stable") == r.get_index(builds, repo, "dev")
                assert (builds / release / "SmokeProvider.cs3").read_bytes() == original_bytes
            r.publish_commit(builds, "Smoke Stable")
        with r.builds_checkout(checkout) as builds:
            assert r.get_index(builds, repo, "stable")["SmokeProvider"]["version"] == version
            if artifacts is not None:
                export_fixture(builds, repo, version, artifacts)
    print("Verified Gradle output, signed Dev publication and both promotion scopes in local Git.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifacts", type=Path, help="Directory for the verified fixture and its SHA-256 checksum")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        smoke(Path(tmp), args.artifacts)
