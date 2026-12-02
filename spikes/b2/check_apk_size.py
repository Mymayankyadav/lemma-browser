# SPDX-License-Identifier: MPL-2.0
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile


def main():
    parser = argparse.ArgumentParser(description="Report and enforce the B2 arm64 APK budget.")
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()

    baseline = int(Path(__file__).with_name("baseline-bytes.txt").read_text())
    budget = (baseline * 11 + 9) // 10
    size = args.apk.stat().st_size
    with args.apk.open("rb") as apk:
        digest = hashlib.file_digest(apk, "sha256").hexdigest()
    with ZipFile(args.apk) as apk:
        libraries = {
            name for name in apk.namelist()
            if name.startswith("lib/") and name.endswith(".so")
        }
    abis = sorted({name.split("/")[1] for name in libraries})
    arm64_gecko = abis == ["arm64-v8a"] and "lib/arm64-v8a/libxul.so" in libraries
    passed = arm64_gecko and size <= budget
    print(json.dumps({
        "apk": args.apk.name,
        "sha256": digest,
        "size_bytes": size,
        "baseline_bytes": baseline,
        "budget_bytes": budget,
        "remaining_bytes": budget - size,
        "native_abis": abis,
        "arm64_gecko": arm64_gecko,
        "passed": passed,
    }, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
