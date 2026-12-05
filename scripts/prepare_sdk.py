"""Build the compile/test API from CloudStream's locked stable source revision."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile


LOCK = Path(__file__).resolve().parents[1] / "gradle" / "cloudstream-api.properties"
UPSTREAM = "https://github.com/recloudstream/cloudstream.git"
API_CLASSES = {
    "com/lagradost/cloudstream3/MainAPI.class",
    "com/lagradost/cloudstream3/plugins/BasePlugin.class",
    "com/lagradost/cloudstream3/plugins/Plugin.class",
    "com/lagradost/cloudstream3/plugins/CloudstreamPlugin.class",
    "com/lagradost/cloudstream3/utils/DrmExtractorLink.class",
}


def read_lock():
    values = dict(line.split("=", 1) for line in LOCK.read_text().splitlines()
                  if line and not line.startswith("#"))
    if not re.fullmatch(r"[0-9a-f]{40}", values["commit"]):
        raise ValueError("The CloudStream API must be pinned by full source commit.")
    return values


def check_jar(directory, commit):
    metadata = json.loads((directory / "source.json").read_text())
    jar = directory / "classes.jar"
    if metadata["commit"] != commit or metadata["sha256"] != hashlib.sha256(jar.read_bytes()).hexdigest():
        raise ValueError(f"Cached API verification failed in {directory}. Remove that cache entry and retry.")
    with zipfile.ZipFile(jar) as archive:
        missing = API_CLASSES.difference(archive.namelist())
        if missing:
            raise ValueError(f"Incomplete API jar (missing {sorted(missing)}).")


def prepare(cache):
    lock = read_lock()
    commit = lock["commit"]
    output = cache / commit
    if output.exists():
        check_jar(output, commit)
        return
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache) as temporary:
        workspace = Path(temporary)
        source = workspace / "cloudstream"
        subprocess.run(["git", "init", "--quiet", str(source)], check=True)
        subprocess.run(["git", "-C", str(source), "fetch", "--quiet", "--depth=1", UPSTREAM, commit], check=True)
        subprocess.run(["git", "-C", str(source), "checkout", "--quiet", "--detach", "FETCH_HEAD"], check=True)
        checkout = subprocess.check_output(["git", "-C", str(source), "rev-parse", "HEAD"], text=True).strip()
        if checkout != commit:
            raise ValueError("The upstream checkout differs from the locked revision.")
        catalog = (source / "gradle" / "libs.versions.toml").read_text(encoding="utf-8")
        version = re.search(r'^versionName\s*=\s*"([^"]+)"', catalog, re.MULTILINE)
        if not version or version.group(1) != lock["version"]:
            raise ValueError("The upstream host version differs from the API lock.")
        wrapper = source / ("gradlew.bat" if os.name == "nt" else "gradlew")
        command = [str(wrapper), "--no-daemon", "--no-configuration-cache", "--max-workers=2"]
        # Upstream copyJar reads the already-built debug classes from a directory.
        # Build its exact inputs first; the aggregate :app:build would also build
        # and sign APKs. Generating the plugin API needs neither signing nor APKs.
        subprocess.run(command + [":app:bundlePrereleaseDebugClassesToCompileJar", ":library:jvmJar"],
                       cwd=source, check=True)
        subprocess.run(command + [":app:makeJar", "-x", ":app:build"], cwd=source, check=True)
        staging = workspace / "sdk"
        staging.mkdir()
        jar = staging / "classes.jar"
        shutil.copyfile(source / "app" / "build" / "classes.jar", jar)
        (staging / "source.json").write_text(json.dumps({
            "version": lock["version"], "commit": commit, "sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
        }) + "\n")
        check_jar(staging, commit)
        try:
            staging.rename(output)
        except OSError:
            # Another simultaneous build may already have installed this revision.
            if not output.is_dir():
                raise
            check_jar(output, commit)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    prepare(parser.parse_args().cache.resolve())
