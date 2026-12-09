# SPDX-License-Identifier: GPL-3.0-or-later
"""Run the draft catalog's JVM tests before the CloudStream module is registered."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from xml.etree import ElementTree


class TubiCatalogBuild(unittest.TestCase):
    def test_catalog(self):
        root = Path(__file__).resolve().parents[1]
        source = root / "plugins/Tubi/src"
        with tempfile.TemporaryDirectory() as folder:
            project = Path(folder)
            shutil.copytree(source, project / "src")
            (project / "settings.gradle.kts").write_text('rootProject.name = "tubi-catalog-tests"\n')
            (project / "build.gradle.kts").write_text(
                'plugins { kotlin("jvm") version "2.4.0" }\n'
                'repositories { mavenCentral() }\n'
                'dependencies {\n'
                '    implementation("org.jsoup:jsoup:1.22.1")\n'
                '    testImplementation("junit:junit:4.13.2")\n'
                '}\n'
            )
            wrapper = root / ("gradlew.bat" if os.name == "nt" else "gradlew")
            subprocess.run([str(wrapper), "-p", str(project), "test"], check=True)
            report = project / "build/test-results/test/TEST-org.animatinee.tubi.TubiCatalogTest.xml"
            count = int(ElementTree.parse(report).getroot().attrib["tests"])
            self.assertGreater(count, 0)
            print(f"Tubi catalog tests passed: {count}", flush=True)
