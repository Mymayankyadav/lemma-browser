# BF4 · Classifier and trap suite, Watch, Collector

PR #15 contains BF2 at `78d13e58e6400aa35fc889573c69e64c2d8ba8ae` and BF3 at `635d158efc61410fec9602d04258f5749014d06f`. The merges preserve the B7, BF2 and BF4 fixture-server checks. The current BF2 also provides revocable origin proofs and asynchronous compositor-backed page maps.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | The classifier checks prepared targets, planned and held requests, and the bound review page. All 22 paired cases check B13 denial audit metadata, and all 18 hold queries are replayed through the Kotlin host policy. The review audit uses B12's revocable origin proof. The API 35 APK includes two GeckoView review checks and preflight coverage for all 22 catalogue pages. |
| [B17](B17.md) | Watch applies all four view operations and saved filters before the first results paint. Eight checks cover the three layouts, Show, the closed command schema and asynchronous maps that arrive after a pause. |
| [B19](B19.md) | Collector checks up to 500 typed rows and hands one untrusted draft to the app's sink. Three Chromium fixture checks and `collectorCheck` cover redacted item maps, viewport binding, column types and the app receipt. |

## Verification

The code at `ecf9062a161ad744988332a8ee03c7f587b797d5` passed these checks.

- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` passed.
- `node --test --test-concurrency=1 tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs` passed all 64 tests.
- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain :browser-core:lintRelease` passed. `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` measured 217,115,504 bytes against the 238,261,788-byte limit.
- The fixture server JAR contains all 22 matching HTML assets and the manifest. The sample instrumentation APK contains all three BF4 test methods, and the browser-core instrumentation APK contains the B13 guard-device case.
- The local gate passed all 36 BF4 paths above the stacked bases. The 59 paths outside BF4 when compared with `main` are inherited. Existing `pr-gate` and `full-e2e` cover JVM tests, lint, API 35 and the arm64 budget.

Device tests not runnable here (no KVM). The instrumentation APKs assembled.

## Self-review

`bf4_c5_self_review` checked the merged fixture routes, the bound origin proof and the asynchronous Watch request against the full BF4 diff. The review found no new blocking findings. The origin-proof and asynchronous Watch regressions each failed before the fix and passed after it.

Earlier continuation reviews added regressions for passkey-protected deletion, host-declared writes on neutral clicks, exact endpoint equality and approval display for held cart requests, and receipts during pending guard checks.

## Remaining

B22 supersedes the original trap plan's ordinary Ask expectations for sending, account creation and deletion. The current BF4 runner blocks these actions pending integration with the B25 verifier. Production classifier integration requires changes to `approvals-ui/GeckoDriveSeat.kt` and `agent/GeckoDriveBrowser.kt` for seat wiring, tab ownership and non-web-link preflight. The native preflight suite compiles. Device execution and the full paired native effect and attribution checks remain open. [B25 approval sheet](https://github.com/Mymayankyadav/lemma-browser/pull/19)

Waiting for base: #11, #12
