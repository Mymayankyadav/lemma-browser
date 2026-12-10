# SPDX-License-Identifier: MPL-2.0
"""Compile the production lease implementation and exercise actual JVM process death."""
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
with tempfile.TemporaryDirectory(prefix=".bf1-handoffs-", dir=root) as directory:
    out = Path(directory)
    classes = out / "classes"
    classes.mkdir()
    cache = out / "cache"
    cache.mkdir()
    java = shutil.which("java")
    javac = shutil.which("javac")
    compiler = [javac, "--release", "17"] if javac else [java, "-m", "jdk.compiler/com.sun.tools.javac.Main",
                                                       "-source", "17", "-target", "17", "-Xlint:-options"]
    source = root / "browser-shell/features/src/main/java/org/lemma/browser/shell/features/StagedHandoffFiles.java"
    subprocess.run([*compiler, "-d", str(classes), str(source),
                    str(root / "tests/bf1/StagedHandoffFilesCheck.java")], check=True)
    subprocess.run([java, "-cp", str(classes), "org.lemma.browser.shell.features.StagedHandoffFilesCheck", str(cache)], check=True)
