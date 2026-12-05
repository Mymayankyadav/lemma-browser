#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
set -euo pipefail

# The test requires a single fresh emulator.
mapfile -t devices < <(adb devices | awk 'NR > 1 && NF {print $1, $2}')
[[ "${#devices[@]}" -eq 1 && ${devices[0]} =~ ^emulator-[0-9]+[[:space:]]device$ ]]
serial=${devices[0]%% *}
[[ "$(adb -s "$serial" emu avd name | tr -d '\r' | head -n 1)" == b5 ]]
[[ "$(adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
[[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb -s "$serial" shell getprop ro.debuggable | tr -d '\r')" == 1 ]]

# Restrict the disposable AOSP guest after B5. Reverse ADB forwards local sockets.
adb -s "$serial" shell cmd connectivity airplane-mode enable
adb -s "$serial" shell svc wifi disable
# The cellular service can be unavailable on an emulator. The output filters and
# interface checks below enforce loopback-only networking for every guest.
if [[ "$(adb -s "$serial" shell service check phone | tr -d '\r')" == 'Service phone: found' ]]; then
    adb -s "$serial" shell svc data disable
fi
adb -s "$serial" root
for attempt in 1 2 3 4 5; do
    uid=$(timeout 5s adb -s "$serial" shell id -u 2>/dev/null | tr -d '\r' || true)
    if [[ "$uid" == 0 ]]; then break; fi
    if [[ "$attempt" -eq 5 ]]; then
        echo 'B4 could not verify disposable guest administration.' >&2
        exit 1
    fi
    sleep 1
done
adb -s "$serial" shell iptables -w 5 -I OUTPUT 1 '!' -o lo -j DROP
adb -s "$serial" shell ip6tables -w 5 -I OUTPUT 1 '!' -o lo -j DROP
adb -s "$serial" shell 'for link in /sys/class/net/*; do
    iface=${link##*/}
    if [ "$iface" != lo ]; then ip link set dev "$iface" down || exit 1; fi
done'

guest_isolated() {
    local routes4 routes6 addrs rules4 rules6
    rules4=$(adb -s "$serial" shell iptables -w 5 -S OUTPUT | tr -d '\r') || return 1
    rules6=$(adb -s "$serial" shell ip6tables -w 5 -S OUTPUT | tr -d '\r') || return 1
    [[ "$(awk '/^-A OUTPUT / {print; exit}' <<< "$rules4")" == '-A OUTPUT ! -o lo -j DROP' ]] || return 1
    [[ "$(awk '/^-A OUTPUT / {print; exit}' <<< "$rules6")" == '-A OUTPUT ! -o lo -j DROP' ]] || return 1
    routes4=$(adb -s "$serial" shell ip -4 route show table all) || return 1
    routes6=$(adb -s "$serial" shell ip -6 route show table all) || return 1
    addrs=$(adb -s "$serial" shell ip -o addr show up scope global) || return 1
    [[ -z "${addrs//$'\r'/}" ]] &&
        ! grep -q '^default[[:space:]]' <<< "$routes4"$'\n'"$routes6"
}
for attempt in 1 2 3 4 5; do
    if guest_isolated; then break; fi
    if [[ "$attempt" -eq 5 ]]; then
        echo 'B4 requires verified loopback-only guest networking.' >&2
        exit 1
    fi
    sleep 1
done

mkdir -p evidence
git rev-parse HEAD >evidence/b4-source.txt
node --test spikes/b4/test/guard.test.mjs
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT
javac -Xlint:all -Werror -d "$classes" \
  spikes/b4/src/main/java/org/lemma/browser/b4/NavigationPolicy.java \
  spikes/b4/test/NavigationPolicyCheck.java
java -cp "$classes" org.lemma.browser.b4.NavigationPolicyCheck
rm -rf -- "$classes"
trap - EXIT

./gradlew --dependency-verification strict -I spikes/b4/include.gradle :b4:assembleDebug :b4:assembleDebugAndroidTest
sha256sum spikes/b4/build/outputs/apk/debug/*.apk spikes/b4/build/outputs/apk/androidTest/debug/*.apk \
  >evidence/b4-checksums.sha256

node spikes/b4/fixtures/run.mjs >evidence/b4-fixture.log 2>&1 &
server=$!
cleanup() {
    local result=$?
    adb -s "$serial" reverse --remove tcp:8766 >/dev/null 2>&1 || true
    kill "$server" 2>/dev/null || true
    return "$result"
}
trap cleanup EXIT

for attempt in 1 2 3 4 5; do
    kill -0 "$server"
    if curl --noproxy '*' --fail --silent --show-error http://127.0.0.1:8766/stats >evidence/b4-counters.json; then break; fi
    if [[ "$attempt" -eq 5 ]]; then exit 1; fi
    sleep 1
done
python3 - <<'PYTEST'
import json
from pathlib import Path
assert json.loads(Path("evidence/b4-counters.json").read_text()) == {
    "page": 0, "worker": 0, "protectedHost": 0, "protectedPath": 0,
}
PYTEST

adb -s "$serial" reverse tcp:8766 tcp:8766
guest_isolated
status=0
ANDROID_SERIAL="$serial" ./gradlew --dependency-verification strict -I spikes/b4/include.gradle \
  :b4:connectedDebugAndroidTest || status=$?
adb -s "$serial" logcat -d -s LemmaB4Fixture:I '*:S' >evidence/b4-native.log
curl --noproxy '*' --fail --silent --show-error http://127.0.0.1:8766/stats >evidence/b4-counters.json
guest_isolated
[[ "$status" -eq 0 ]]

python3 - <<'PYTEST'
import json
from pathlib import Path
import re
from xml.etree import ElementTree as ET

expected = {
    "testOwnedFixtureRequestsAndNavigation",
    "testWarmReopenKeepsOwnedFixtureGuarded",
}
reports = Path("spikes/b4/build/outputs/androidTest-results/connected").rglob("TEST-*.xml")
tests = [test for report in reports for test in ET.parse(report).iter("testcase")
         if test.get("classname") == "org.lemma.browser.b4.RequestGuardTest"]
assert len(tests) == len(expected) and {test.get("name") for test in tests} == expected, (
    "Incomplete B4 instrumentation coverage"
)
assert all(test.find(outcome) is None for test in tests for outcome in ("failure", "error", "skipped")), (
    "B4 instrumentation did not pass"
)
summary = ET.Element("testsuite", {"name": "B4 exact native fixture", "tests": str(len(tests))})
for test in tests:
    ET.SubElement(summary, "testcase", {key: test.get(key, "") for key in ("classname", "name", "time")})
ET.ElementTree(summary).write("evidence/b4-instrumentation.xml", encoding="utf-8", xml_declaration=True)
log = Path("evidence/b4-native.log").read_text()
for event in ("protected=listener-denied-without-receipt",
              "protected-host=checkout-and-payments-denied-without-receipt",
              "worker source=service-worker initiating-origin=http://127.0.0.1:8766 tab-origin=http://127.0.0.1:8766",
              "worker-unattributed=native-denied-without-receipt", "upi=delegate-denied", "intent=delegate-denied",
              "navigation=revoked-worker-without-receipt", "warm-reopen=refused-without-receipt",
              "native-request-to-page-ms=", "timeout-to-refused-page-ms="):
    assert event in log, event
bridge_timing = re.search(r"native-bridge-round-trip-ms=(\d+)", log)
assert bridge_timing and 0 < int(bridge_timing.group(1)) < 600, "missing or expired native bridge measurement"
counts = json.loads(Path("evidence/b4-counters.json").read_text())
assert counts == {"page": 1, "worker": 1, "protectedHost": 0, "protectedPath": 0}, counts
PYTEST
