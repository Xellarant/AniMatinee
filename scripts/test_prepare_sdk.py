import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import prepare_sdk


class SdkCacheTest(unittest.TestCase):
    def write_cache(self, directory, classes):
        commit = prepare_sdk.read_lock()["commit"]
        cache = directory / commit
        cache.mkdir()
        jar = cache / "classes.jar"
        with zipfile.ZipFile(jar, "w") as archive:
            for name in sorted(classes):
                archive.writestr(name, b"fixture")
        (cache / "source.json").write_text(json.dumps({
            "commit": commit,
            "sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
        }))
        return jar

    def test_valid_cache_does_not_fetch_and_changed_bytes_fail(self):
        with tempfile.TemporaryDirectory() as temp, patch("subprocess.run") as run:
            cache = Path(temp)
            jar = self.write_cache(cache, prepare_sdk.API_CLASSES)
            prepare_sdk.prepare(cache)
            run.assert_not_called()
            with jar.open("ab") as artifact:
                artifact.write(b"changed")
            with self.assertRaisesRegex(ValueError, "verification failed"):
                prepare_sdk.prepare(cache)

    def test_digest_matching_incomplete_jar_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            cache = Path(temp)
            self.write_cache(cache, {"com/lagradost/cloudstream3/MainAPI.class"})
            with self.assertRaisesRegex(ValueError, "Incomplete API jar"):
                prepare_sdk.prepare(cache)
