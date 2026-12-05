# SPDX-License-Identifier: MPL-2.0
"""Retain the exact matched repository error and hashes for known pinned B4 build inputs."""
import hashlib
import html
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from xml.etree import ElementTree as ET

marker = ("org.jetbrains.kotlin.android", "org.jetbrains.kotlin.android.gradle.plugin", "2.2.21")
marker_path = "/".join((marker[0].replace(".", "/"), marker[1], marker[2], marker[1] + "-" + marker[2]))
central = "https://repo.maven.apache.org/maven2/" + marker_path
portal = "https://plugins.gradle.org/m2/" + marker_path
evidence = Path("evidence/b4-dependency.txt")


def retain(findings):
    if findings:
        evidence.parent.mkdir(exist_ok=True)
        with evidence.open("a") as out:
            out.write("\n".join(findings) + "\n")


def gradle_marker_events(log):
    findings = []
    for line in log.splitlines():
        for source in (central, portal):
            artifact = re.search(re.escape(source) + r"\.(pom|module)(?:\.[a-z0-9]+)?", line)
            if not artifact:
                continue
            method = re.search(r"\b(GET|HEAD)\b", line)
            status = re.search(r"(?:status code|HTTP(?:/[0-9.]+)?)\s+([1-5][0-9]{2})", line)
            event = "download" if "Downloading" in line else "missing" if "Resource missing" in line else "reference"
            findings.append(f"Gradle {method.group(1) if method else 'request'} "
                            f"{artifact.group(0)} {status.group(1) if status else event}")

    failed_marker = any("org.jetbrains.kotlin.android.gradle.plugin" in line and
                        any(phrase in line for phrase in ("could not resolve", "failed verification", "missing"))
                        for line in log.splitlines() if "--info" not in line)
    if failed_marker:
        # Fetch only the exact existing official coordinate, using the runner's normal TLS and proxy path.
        with TemporaryDirectory() as scratch:
            for method, suffix in (("HEAD", ".pom"), ("GET", ".pom"), ("HEAD", ".module")):
                path = Path(scratch) / ("marker" + suffix)
                url = central + suffix
                request = ["curl", "--silent", "--max-time", "10", "--max-filesize", "16384",
                           "--proto", "=https", "--output", str(path), "--write-out", "%{http_code}"]
                if method == "HEAD":
                    request.append("--head")
                result = subprocess.run([*request, url], capture_output=True, text=True, check=False)
                status = result.stdout if re.fullmatch(r"[0-5][0-9]{2}", result.stdout) else "unknown"
                findings.append(f"Official source {method} {url} HTTP {status} curl-exit {result.returncode}")
                if method == "GET" and status == "200" and result.returncode == 0:
                    size = path.stat().st_size
                    with path.open("rb") as data:
                        digest = hashlib.file_digest(data, "sha256").hexdigest()
                    findings.append(f"Official marker POM bytes {size} sha256 {digest}")

    findings = list(dict.fromkeys(findings))
    retain(findings)
    for finding in findings:
        print(finding)


if len(sys.argv) == 2:
    gradle_marker_events(Path(sys.argv[1]).read_text(errors="replace"))
    raise SystemExit(0)

known = {
    marker,
    ("org.mozilla.geckoview", "geckoview", "145.0.20251124145406"),
    ("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.20"),
    ("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.21"),
}
reports = sorted(Path("build/reports/dependency-verification").glob("at-*/dependency-verification-report.html"))
if not reports:
    raise SystemExit(0)
report = html.unescape(reports[-1].read_text(errors="replace"))
items = ET.parse("gradle/verification-metadata.xml").getroot()
cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
findings = []
pins = {
    (tuple(component.get(key) for key in ("group", "name", "version")), artifact.get("name")):
        sorted(digest.get("value") for digest in artifact.findall("{*}sha256") if digest.get("value"))
    for component in items.findall(".//{*}component")
    for artifact in component.findall("{*}artifact")
}
plain = re.sub(r"<[^>]+>", " ", report)
for coord in sorted(known):
    stem = coord[1] + "-" + coord[2]
    for name in (stem + suffix for suffix in (".pom", ".module", ".jar", ".aar")):
        excerpts = [line for line in plain.splitlines() if name in line]
        if not excerpts:
            continue
        reported = set(re.findall(r"(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])", "\n".join(excerpts)))
        cached = []
        for path in cache.joinpath(*coord).glob("*/" + name):
            with path.open("rb") as data:
                cached.append(hashlib.file_digest(data, "sha256").hexdigest())
        findings.extend(("artifact " + ":".join(coord) + ":" + name,
                         "pinned-sha256 " + " ".join(pins.get((coord, name), [])),
                         "report-line-sha256 " + " ".join(sorted(reported)),
                         "cached-sha256 " + " ".join(sorted(set(cached)))))
retain(findings)
