#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Run the pure mini/tab JVM tests with existing verified build dependencies.

Usage: python tests/mini/run-jvm-tests.py --gradle-cache /path/to/gradle-cache
This never downloads anything. Android views, adapters, lint, and device tests
still run through the normal Gradle/Android suite.
"""
import argparse
from pathlib import Path
import subprocess
import tempfile


def one(root, pattern):
    found = sorted(root.glob(pattern))
    if not found:
        raise SystemExit(f"Required cached dependency is missing: {pattern}")
    return str(found[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle-cache", required=True, type=Path)
    args = parser.parse_args()
    cache = args.gradle_cache.resolve()
    modules = cache / "caches/modules-2/files-2.1"
    compiler = one(modules, "org.jetbrains.kotlin/kotlin-compiler-embeddable/2.2.21/*/*.jar")
    stdlib = one(modules, "org.jetbrains.kotlin/kotlin-stdlib/2.2.21/*/*.jar")
    reflect = one(modules, "org.jetbrains.kotlin/kotlin-reflect/1.6.10/*/*.jar")
    coroutines = one(modules, "org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.8.0/*/*.jar")
    annotations = one(modules, "org.jetbrains/annotations/13.0/*/*.jar")
    junit = one(cache, "wrapper/dists/gradle-8.13-bin/*/gradle-8.13/lib/junit-4.13.2.jar")
    hamcrest = one(cache, "wrapper/dists/gradle-8.13-bin/*/gradle-8.13/lib/hamcrest-core-1.3.jar")

    repo = Path(__file__).resolve().parents[2]
    mini = "browser-shell/mini/src/main/java/org/lemma/browser/shell/mini/"
    tabs = "browser-shell/tabs/src/main/java/org/lemma/browser/shell/tabs/"
    shell = "browser-shell/src/main/java/org/lemma/browser/shell/"
    tests = "browser-shell/src/test/java/org/lemma/browser/shell/"
    sources = [
        mini + "MiniBrowserController.kt", mini + "MiniBrowserLayout.kt", mini + "MiniMediaPolicy.kt",
        mini + "MiniGestureSession.kt", mini + "MiniFaviconPolicy.kt", mini + "MiniFaviconImage.kt", mini + "MiniFaviconHead.kt",
        tabs + "MiniPersonalTabs.kt", shell + "ManualTabs.kt", shell + "PersonalTabStore.kt", shell + "WebAddress.kt",
        tests + "mini/MiniBrowserControllerTest.kt", tests + "mini/MiniMediaPolicyTest.kt",
        tests + "mini/MiniGestureSessionTest.kt", tests + "mini/MiniFaviconTest.kt",
        tests + "tabs/MiniPersonalTabsTest.kt", tests + "ManualTabsTest.kt",
        tests + "PersonalTabStoreTest.kt", tests + "WebAddressTest.kt",
    ]
    test_names = [
        "mini.MiniBrowserControllerTest", "mini.MiniMediaPolicyTest", "mini.MiniGestureSessionTest", "mini.MiniFaviconTest",
        "tabs.MiniPersonalTabsTest",
        "ManualTabsTest", "PersonalTabStoreTest", "WebAddressTest",
    ]
    output_root = repo / "build/mini-offline"
    output_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="classes-", dir=output_root) as build:
        jars = ":".join([stdlib, junit, hamcrest])
        subprocess.run([
            "java", f"-Djava.io.tmpdir={build}", "-cp",
            ":".join([compiler, coroutines, stdlib, reflect, annotations]),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17",
            "-classpath", jars, "-d", build, *sources,
        ], cwd=repo, check=True)
        subprocess.run([
            "java", f"-Djava.io.tmpdir={build}", "-cp", f"{build}:{jars}", "org.junit.runner.JUnitCore",
            *(f"org.lemma.browser.shell.{name}" for name in test_names),
        ], cwd=repo, check=True)


if __name__ == "__main__":
    main()
