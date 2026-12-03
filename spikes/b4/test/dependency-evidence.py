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
}
reports = sorted(Path("build/reports/dependency-verification").glob("at-*/dependency-verification-report.html"))
if not reports:
    raise SystemExit(0)
report = html.unescape(reports[-1].read_text(errors="replace"))
items = ET.parse("gradle/verification-metadata.xml").getroot()
cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
findings = []
for component in items.findall(".//{*}component"):
    coord = tuple(component.get(key) for key in ("group", "name", "version"))
    if coord not in known:
        continue
    for artifact in component.findall("{*}artifact"):
        name = artifact.get("name")
        if not name or name not in report:
            continue
        actual = set()
        plain = re.sub(r"<[^>]+>", " ", report)
        excerpts = [line for line in plain.splitlines() if name in line]
        for line in excerpts:
            actual.update(re.findall(r"(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])", line))
        pinned = sorted(x.get("value") for x in artifact.findall("{*}sha256") if x.get("value"))
        cached = []
        for path in cache.joinpath(*coord).glob("*/" + name):
            with path.open("rb") as data:
                cached.append(hashlib.file_digest(data, "sha256").hexdigest())
        findings.extend(("artifact " + ":".join(coord) + ":" + name,
                         "pinned-sha256 " + " ".join(pinned),
                         "report-line-sha256 " + " ".join(sorted(actual)),
                         "cached-sha256 " + " ".join(sorted(set(cached)))))
if findings:
    Path("evidence").mkdir(exist_ok=True)
    Path("evidence/b4-dependency.txt").write_text("\n".join(findings) + "\n")
