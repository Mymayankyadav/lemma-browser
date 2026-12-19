#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Compile B54's native production API, shared CI cases and related existing tab tests.

Pass a directory of the already pinned Kotlin/JUnit jars. Every jar is verified against
the unchanged repository verification metadata. This helper downloads nothing and
does not run emulators, Android instrumentation, browser automation or full suites.
"""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess
import tempfile
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jars", type=Path)
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[2]
    jars = sorted(args.jars.resolve().glob("*.jar"))
    if not jars:
        raise SystemExit("No pinned JVM jars found")
    metadata = ET.parse(repo / "gradle/verification-metadata.xml").getroot()
    ns = {"v": metadata.tag.split("}")[0][1:]}
    digests = {}
    for artifact in metadata.findall(".//v:artifact", ns):
        digests.setdefault(artifact.get("name"), set()).update(
            item.get("value") for item in artifact.findall("v:sha256", ns)
        )
    for jar in jars:
        if hashlib.sha256(jar.read_bytes()).hexdigest() not in digests.get(jar.name, set()):
            raise SystemExit("JVM jar does not match pinned verification metadata: " + jar.name)
    sources = [
        "browser-core/src/main/java/org/lemma/browser/core/resources/LocalResourceTabs.kt",
        "browser-shell/src/main/java/org/lemma/browser/shell/resources/ResourceTabSwitcher.kt",
        "testing/src/debug/kotlin/org/lemma/browser/testing/FakeLocalResourceViewer.kt",
        "sample/src/sharedTest/java/org/lemma/browser/sample/B54LocalResourceContractTest.kt",
        "sample/src/androidTest/java/org/lemma/browser/sample/B54LocalResourceFixture.kt",
        "browser-shell/tabs/src/main/java/org/lemma/browser/shell/tabs/MiniPersonalTabs.kt",
        "browser-shell/src/test/java/org/lemma/browser/shell/tabs/MiniPersonalTabsTest.kt",
    ]
    classpath = os.pathsep.join(map(str, jars))
    build = repo / "build/b54-host"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="classes-", dir=build) as temporary:
        subprocess.run([
            "java", "-Djava.io.tmpdir=" + temporary, "-cp", classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", "-classpath", classpath, "-d", temporary,
            *(str(repo / source) for source in sources),
        ], check=True, cwd=repo)
        subprocess.run([
            "java", "-Djava.io.tmpdir=" + temporary, "-cp", temporary + os.pathsep + classpath,
            "org.junit.runner.JUnitCore",
            "org.lemma.browser.sample.B54LocalResourceContractTest",
            "org.lemma.browser.shell.tabs.MiniPersonalTabsTest",
        ], check=True, cwd=repo)


if __name__ == "__main__":
    main()
