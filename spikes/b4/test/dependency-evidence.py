# SPDX-License-Identifier: MPL-2.0
"""Retain the exact matched repository error and hashes for known pinned B4 build inputs."""
import hashlib
import html
import os
from pathlib import Path
import re
from xml.etree import ElementTree as ET

known = {
    ("org.jetbrains.kotlin.android", "org.jetbrains.kotlin.android.gradle.plugin", "2.2.21"),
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
if findings:
    Path("evidence").mkdir(exist_ok=True)
    Path("evidence/b4-dependency.txt").write_text("\n".join(findings) + "\n")
