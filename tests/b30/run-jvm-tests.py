#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Run B30's production registry JUnit tests without an Android SDK.

Usage: python tests/b30/run-jvm-tests.py /path/to/pinned-jvm-jars

The directory must contain the repository's Kotlin 2.2.21 compiler/runtime,
JUnit 4.13.2, Hamcrest, and compiler dependencies. Every jar is checked against
gradle/verification-metadata.xml. This helper never downloads dependencies.
The normal Gradle browser-shell test task remains the primary entry point.
"""

from pathlib import Path
import hashlib
import os
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET


def main():
    root = Path(__file__).resolve().parents[2]
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    jars = sorted(Path(sys.argv[1]).resolve().glob("*.jar"))
    if not jars:
        raise SystemExit("No JVM jars found")
    verification = ET.parse(root / "gradle/verification-metadata.xml").getroot()
    namespace = {"v": verification.tag.split("}")[0][1:]}
    verified = {}
    for artifact in verification.findall(".//v:artifact", namespace):
        verified.setdefault(artifact.get("name"), set()).update(
            item.get("value") for item in artifact.findall("v:sha256", namespace)
        )
    for jar in jars:
        digest = hashlib.sha256(jar.read_bytes()).hexdigest()
        if digest not in verified.get(jar.name, set()):
            raise SystemExit(f"Jar does not match repository verification metadata: {jar.name}")
    classpath = os.pathsep.join(str(jar) for jar in jars)
    shell_sources = root / "browser-shell/src/main/java/org/lemma/browser/shell"
    tab_sources = root / "browser-shell/tabs/src/main/java/org/lemma/browser/shell"
    source = (shell_sources / "ManualTabView.kt").read_text()
    begin = "// B30_MENU_MODEL_BEGIN"
    end = "// B30_MENU_MODEL_END"
    if source.count(begin) != 1 or source.count(end) != 1:
        raise SystemExit("Expected one production B30 model section")
    model = source.split(begin, 1)[1].split(end, 1)[0]
    tests = sorted((root / "browser-shell/src/test").rglob("B30*Test.kt"))
    if not tests:
        raise SystemExit("No B30 JUnit tests found")
    with tempfile.TemporaryDirectory(prefix="lemma-b30-jvm-", dir=root) as temporary:
        output = Path(temporary)
        model_file = output / "MenuModel.kt"
        model_file.write_text("package org.lemma.browser.shell\n" + model)
        classes = output / "classes"
        subprocess.run([
            "java", "-Djava.io.tmpdir=" + temporary, "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
            "-d", str(classes), str(model_file), str(shell_sources / "ManualTabs.kt"),
            str(shell_sources / "WebAddress.kt"), str(tab_sources / "TabGroups.kt"),
            *(str(test) for test in tests),
        ], check=True)
        subprocess.run([
            "java", "-Djava.io.tmpdir=" + temporary, "-cp", str(classes) + os.pathsep + classpath, "org.junit.runner.JUnitCore",
            *("org.lemma.browser.shell." + test.stem for test in tests),
        ], check=True)


if __name__ == "__main__":
    main()
