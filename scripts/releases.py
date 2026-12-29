"""Build independent CloudStream releases and promote their original signed bytes."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import uuid
import zipfile


SIGNATURE_TOOL = Path(__file__).with_name("ReleaseSignature.java").resolve()
MODULE = re.compile(r"[A-Za-z][A-Za-z0-9_-]*")
REPOSITORY = re.compile(r"[\w.-]+/[\w.-]+")
CHANNELS = {"stable": ("", "anm"), "dev": ("dev", "anmdev")}


def run(*args, cwd=None, **kwargs):
    return subprocess.run(args, cwd=cwd, check=True, **kwargs)


def git(root, *args):
    return run("git", "-C", root, *args, capture_output=True, text=True).stdout.strip()


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes((json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n").encode())


def read_json(path):
    return json.loads(path.read_bytes())


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def relative_bundle(name, version):
    if not isinstance(name, str) or not MODULE.fullmatch(name):
        raise ValueError(f"Invalid module name {name!r}")
    if type(version) is not int or not 0 < version < 2**31:
        raise ValueError(f"Invalid CloudStream version {version!r}")
    return Path("artifacts", name, str(version))


def raw_url(repo, path):
    if not REPOSITORY.fullmatch(repo):
        raise ValueError("Invalid GitHub repository")
    return f"https://raw.githubusercontent.com/{repo}/builds/{path.as_posix()}"


def descriptor(repo, channel):
    prefix, code = CHANNELS[channel]
    data = read_json(SIGNATURE_TOOL.parents[1] / prefix / "repo.json")
    path = Path(prefix, "plugins.json")
    if (data["manifestVersion"] != 1 or data["shortCode"] != code
            or data["pluginLists"] != [raw_url("Xellarant/AniMatinee", path)]):
        raise ValueError(f"Invalid {channel} descriptor template")
    data["pluginLists"] = [raw_url(repo, path)]
    return data


def get_index(builds, repo, channel):
    folder = builds / CHANNELS[channel][0]
    if not (folder / "repo.json").exists() and not (folder / "plugins.json").exists():
        return {}
    saved = read_json(folder / "repo.json")
    expected = descriptor(repo, channel)
    if any(saved.get(key) != expected[key] for key in ["manifestVersion", "pluginLists", "shortCode"]):
        raise ValueError(f"Unexpected {channel} descriptor")
    entries = read_json(folder / "plugins.json")
    if not isinstance(entries, list):
        raise ValueError(f"Invalid {channel} index")
    result = {}
    for entry in entries:
        name = entry["internalName"]
        binary = relative_bundle(name, entry["version"]) / (name + ".cs3")
        if name in result or entry["url"] != raw_url(repo, binary):
            raise ValueError(f"Invalid {channel} entry for {name}")
        result[name] = entry
    return result


def put_index(builds, repo, channel, entries):
    folder = builds / CHANNELS[channel][0]
    write_json(folder / "repo.json", descriptor(repo, channel))
    write_json(folder / "plugins.json", [entries[name] for name in sorted(entries)])


def discover(root):
    names = sorted(p.parent.name for p in (root / "plugins").glob("*/build.gradle.kts"))
    for name in names:
        relative_bundle(name, 1)
    return names


def fingerprint(root, name):
    # Hash current working files as well as their paths. Promotion scripts and docs don't change the plugin.
    shared = {"build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
              "scripts/prepare_sdk.py"}
    paths = subprocess.check_output(["git", "-C", root, "ls-files", "-z"]).decode().split("\0")
    h = hashlib.sha256()
    for path in sorted(paths):
        if not path or path.endswith(".md") or path.startswith(f"plugins/{name}/src/test/"):
            continue
        if path.startswith(f"plugins/{name}/") or path in shared or path.startswith(("gradle/", "buildSrc/")):
            h.update(path.encode() + b"\0" + (root / path).read_bytes() + b"\0")
    return h.hexdigest()


def tests_affected_by_event(root, names):
    event_path = os.environ.get("GITHUB_EVENT_PATH")
    if not event_path:
        return set()
    event = read_json(Path(event_path))
    before = event.get("pull_request", {}).get("base", {}).get("sha") or event.get("before")
    if not before:
        return set()
    if not re.fullmatch(r"[a-f0-9]{40}", before):
        raise ValueError("Invalid workflow base SHA")
    if subprocess.run(["git", "-C", root, "cat-file", "-e", before],
                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
        return set(names)  # New ref or rewritten history; exercise the full test suite.
    changed = git(root, "diff", "--name-only", "-z", before, "HEAD").split("\0")
    if any(path.startswith(("tests/contract/", "tests/health/")) for path in changed):
        return set(names)
    return {name for name in names if any(path.startswith(f"plugins/{name}/src/test/") for path in changed)}


def check_binary(binary, entry):
    name, version = entry["internalName"], entry["version"]
    relative_bundle(name, version)
    if entry["fileHash"] != "sha256-" + digest(binary) or entry["fileSize"] != binary.stat().st_size:
        raise ValueError(f"Binary checksum or size mismatch for {name}")
    with zipfile.ZipFile(binary) as archive:
        manifest = json.loads(archive.read("manifest.json"))
        if manifest.get("version") != version or manifest.get("name") != name:
            raise ValueError(f"Embedded manifest mismatch for {name}")
        with archive.open("classes.dex") as dex:
            if dex.read(4) != b"dex\n":
                raise ValueError(f"Missing Android bytecode for {name}")
    if not entry.get("language") or not entry.get("tvTypes"):
        raise ValueError(f"Missing language or tvTypes for {name}")


def build(root, builds, candidates, repo, version, source):
    dev = get_index(builds, repo, "dev")
    candidates.mkdir(parents=True)
    changed = {}
    modules = discover(root)
    for name in modules:
        current = dev.get(name)
        current_fingerprint = None
        if current:
            meta = builds / relative_bundle(name, current["version"]) / "build.json"
            current_fingerprint = read_json(meta)["fingerprint"]
        value = fingerprint(root, name)
        if value != current_fingerprint:
            changed[name] = value
    selected = ",".join(changed)
    print(f"Building plugins: {selected or '(empty catalogue)'}", flush=True)
    wrapper = root / ("gradlew.bat" if os.name == "nt" else "gradlew")
    test_only = tests_affected_by_event(root, modules) - changed.keys()
    if test_only:
        print(f"Testing additional plugins: {', '.join(sorted(test_only))}", flush=True)
        run(str(wrapper), "--no-daemon", "-PaniMatineeModules=" + ",".join(sorted(test_only)), "testDebugUnitTest",
            cwd=root, env=dict(os.environ, PLUGIN_BUILD_VERSION=str(version)))
    run(str(wrapper), "--no-daemon", "-PaniMatineeModules=" + selected, "testDebugUnitTest", "make", "makePluginsJson",
        cwd=root, env=dict(os.environ, PLUGIN_BUILD_VERSION=str(version)))
    entries = read_json(root / "build/plugins.json")
    if sorted(e["internalName"] for e in entries) != sorted(changed):
        raise ValueError("Gradle catalogue differs from selected modules")
    for entry in entries:
        name = entry["internalName"]
        if entry["version"] != version:
            raise ValueError(f"Incorrect CI version for {name}")
        target = candidates / name
        target.mkdir()
        filename = name + ".cs3"
        binary = target / filename
        shutil.copyfile(root / "plugins" / name / "build" / filename, binary)
        entry.update(url=raw_url(repo, relative_bundle(name, version) / filename),
                     fileSize=binary.stat().st_size, fileHash="sha256-" + digest(binary))
        check_binary(binary, entry)
        write_json(target / "build.json", {"source": source, "repository": repo, "fingerprint": changed[name], "plugin": entry})
    write_json(candidates / "plan.json", {"modules": sorted(changed), "version": version, "source": source})


def checksums(folder, name):
    return "".join(f"{digest(folder / file)}  {file}\n" for file in [name + ".cs3", "build.json"]).encode()


def sign(folder, name):
    (folder / "SHA256SUMS").write_bytes(checksums(folder, name))
    run("java", str(SIGNATURE_TOOL), "sign", str(folder))


def verify(folder, repo, name, version):
    relative = relative_bundle(name, version)
    run("java", str(SIGNATURE_TOOL), "verify", str(folder))
    if (folder / "SHA256SUMS").read_bytes() != checksums(folder, name):
        raise ValueError(f"Invalid release checksums for {name}")
    metadata = read_json(folder / "build.json")
    entry = metadata["plugin"]
    if (metadata["repository"] != repo or entry["internalName"] != name or entry["version"] != version
            or entry["url"] != raw_url(repo, relative / (name + ".cs3"))):
        raise ValueError("Bundle identity differs from requested release")
    check_binary(folder / (name + ".cs3"), entry)
    return metadata


def expected_files(name):
    return {name + ".cs3", "build.json", "SHA256SUMS", "SHA256SUMS.sig", "signing-cert.der"}


class GitHubReleases:
    def __init__(self, repo):
        self.repo = repo

    def store(self, candidate, name, version, source, destination):
        tag = f"{name}-v{version}"
        info = subprocess.run(["gh", "release", "view", tag, "--repo", self.repo, "--json", "isDraft,assets"],
                              text=True, capture_output=True)
        if info.returncode:
            if "release not found" not in info.stderr.lower() and "HTTP 404" not in info.stderr:
                raise RuntimeError(info.stderr.strip())
            run("gh", "release", "create", tag, "--draft", "--target", source, "--title", tag, "--notes",
                f"Signed AniMatinee build from {source}.", "--repo", self.repo)
            state = {"isDraft": True, "assets": []}
        else:
            state = json.loads(info.stdout)
        names = {asset["name"] for asset in state["assets"]}
        files = expected_files(name)
        if state["isDraft"]:
            # A prior run may have stopped after creating its draft. Reuse its completed bundle;
            # replace incomplete draft assets together before making anything publicly visible.
            if names != files:
                run("gh", "release", "upload", tag, *[str(candidate / f) for f in sorted(files)],
                    "--clobber", "--repo", self.repo)
        elif names != files:
            raise ValueError(f"Published release {tag} has missing or unexpected files")
        destination.mkdir()
        for file in sorted(files):
            run("gh", "release", "download", tag, "--pattern", file, "--dir", destination, "--repo", self.repo)
        metadata = verify(destination, self.repo, name, version)
        inputs = read_json(candidate / "build.json")
        if metadata["source"] != source or metadata["fingerprint"] != inputs["fingerprint"]:
            raise ValueError(f"Release {tag} already exists for different sources")
        if state["isDraft"]:
            run("gh", "release", "edit", tag, "--draft=false", "--latest=false", "--repo", self.repo)
        return metadata


def publish(builds, candidates, repo, version, source, releases):
    plan = read_json(candidates / "plan.json")
    if plan["source"] != source or plan["version"] != version:
        raise ValueError("Candidate plan differs from the publishing workflow")
    dev = get_index(builds, repo, "dev")
    stable = get_index(builds, repo, "stable")
    for name in plan["modules"]:
        relative = relative_bundle(name, version)
        if name == "SmokeProvider" and isinstance(releases, GitHubReleases):
            raise ValueError("The test fixture cannot be published")
        candidate = candidates / name
        metadata = read_json(candidate / "build.json")
        entry = metadata["plugin"]
        if (entry["internalName"], entry["version"], metadata["source"], metadata["repository"]) != (name, version, source, repo):
            raise ValueError("Candidate identity mismatch")
        check_binary(candidate / (name + ".cs3"), entry)
        current = dev.get(name)
        if current and current["version"] > version:
            continue
        if current:
            old_folder = builds / relative_bundle(name, current["version"])
            old = read_json(old_folder / "build.json")
            if old["fingerprint"] == metadata["fingerprint"]:
                if current["version"] == version:
                    verify(old_folder, repo, name, version)
                continue
            if current["version"] == version:
                raise ValueError("A published version cannot identify different inputs")
        sign(candidate, name)
        verify(candidate, repo, name, version)
        with tempfile.TemporaryDirectory() as scratch:
            downloaded = Path(scratch) / "release"
            released = releases.store(candidate, name, version, source, downloaded)
            # Verify the actual release asset bytes, including during recovery from a previous run.
            checked = verify(downloaded, repo, name, version)
            if checked != released or checked["source"] != source or checked["fingerprint"] != metadata["fingerprint"]:
                raise ValueError("Release assets differ from the candidate identity")
            destination = builds / relative
            if destination.exists():
                if any((destination / f).read_bytes() != (downloaded / f).read_bytes() for f in expected_files(name)):
                    raise ValueError("Immutable builds path already contains different bytes")
            else:
                shutil.copytree(downloaded, destination)
            dev[name] = checked["plugin"]
    put_index(builds, repo, "dev", dev)
    put_index(builds, repo, "stable", stable)


def promote(builds, repo, scope, plugin="", release=""):
    dev = get_index(builds, repo, "dev")
    stable = get_index(builds, repo, "stable")
    if scope == "all-latest":
        if plugin or release:
            raise ValueError("all-latest does not accept a module or release")
        selected = {name: entry["version"] for name, entry in dev.items()}
    elif scope == "one-plugin" and plugin in dev:
        version = dev[plugin]["version"]
        if release:
            tag = re.fullmatch(re.escape(plugin) + r"-v([1-9][0-9]*)", release)
            if not tag:
                raise ValueError("Invalid release tag for the selected module")
            version = int(tag[1])
            if version > dev[plugin]["version"]:
                raise ValueError("Release is newer than Dev")
        selected = {plugin: version}
    else:
        raise ValueError("Select an available Dev plugin")
    for name, version in selected.items():
        if version < stable.get(name, {}).get("version", 0):
            raise ValueError(f"Stable downgrade refused for {name}; publish a new build")
        entry = verify(builds / relative_bundle(name, version), repo, name, version)["plugin"]
        if version == dev[name]["version"] and dev[name] != entry:
            raise ValueError("Dev index differs from signed release")
        if version == stable.get(name, {}).get("version") and stable[name] != entry:
            raise ValueError("Stable version cannot change binary")
        stable[name] = entry
    put_index(builds, repo, "stable", stable)


def fetch_builds(root):
    ref = "refs/heads/builds"
    exists = subprocess.run(["git", "-C", root, "ls-remote", "--exit-code", "--heads", "origin", ref],
                            stdout=subprocess.DEVNULL)
    if exists.returncode == 2:
        return None
    if exists.returncode:
        raise RuntimeError("Could not read the builds branch on origin")
    git(root, "fetch", "--no-tags", "origin", ref)
    return git(root, "rev-parse", "FETCH_HEAD")


@contextmanager
def builds_checkout(root):
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "builds"
        revision = fetch_builds(root)
        if revision is None:
            git(root, "-c", "core.autocrlf=false", "worktree", "add", "--detach", "--no-checkout", str(path), "HEAD")
            git(path, "switch", "--orphan", "bootstrap-" + uuid.uuid4().hex)
        else:
            # Signed checksums and build metadata are byte-sensitive. Do not let
            # the user's Windows autocrlf setting rewrite them on checkout.
            git(root, "-c", "core.autocrlf=false", "worktree", "add", "--detach", str(path), revision)
        try:
            yield path
        finally:
            git(root, "worktree", "remove", "--force", str(path))


def commit_builds(builds, message):
    git(builds, "add", "-A")
    if git(builds, "diff", "--cached", "--name-only"):
        git(builds, "-c", "user.name=github-actions[bot]", "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
            "commit", "-m", message)
        return git(builds, "rev-parse", "HEAD")
    return None


def publish_commit(builds, message):
    if commit_builds(builds, message):
        # A changed tip rejects this push, so a rerun can merge against the latest catalogue.
        run("git", "-C", builds, "push", "origin", "HEAD:refs/heads/builds")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["build", "publish", "promote"])
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--candidates", type=Path)
    parser.add_argument("--scope", choices=["all-latest", "one-plugin"], default="all-latest")
    parser.add_argument("--plugin", default="")
    parser.add_argument("--release", default="")
    args = parser.parse_args()
    repo = os.environ["GITHUB_REPOSITORY"]
    root = args.root.resolve()
    with builds_checkout(root) as builds:
        if args.action == "promote":
            promote(builds, repo, args.scope, args.plugin, args.release)
            publish_commit(builds, "Promote verified plugins to Stable")
            return
        version = int(os.environ["GITHUB_RUN_NUMBER"])
        source = os.environ["GITHUB_SHA"]
        if git(root, "rev-parse", "HEAD") != source:
            raise ValueError("Checkout differs from workflow SHA")
        if args.action == "build":
            build(root, builds, args.candidates, repo, version, source)
        else:
            publish(builds, args.candidates, repo, version, source, GitHubReleases(repo))
            publish_commit(builds, f"Publish Dev catalogue for build {version}")


if __name__ == "__main__":
    main()
