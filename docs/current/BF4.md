# BF4 · Classifier and trap suite, Watch, Collector

PR #15 contains the BF2 head `62ef9fdf77f1ee2ed400bd4f927419c07495ba25` and BF3 head `81dfca98ca73a7e348e9114ae9173a45bbfce31d`.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | The classified runner checks live prepared targets and reviews the bound document before input and after applied steps. The paired local suites check 22 cases independently against the classifier and the B13 listener. Two API 35 device tests cover the review transition and the known-checkout handoff when B11 requires read approval. |
| [B17](B17.md) | Watch applies all four view operations and the owner's saved filters before the first results paint. Seven checks cover the three supported result layouts, delayed settings, hydration, long lists, the Show chip and the closed command schema. |
| [B19](B19.md) | Collector validates up to 500 typed rows and hands one untrusted draft to the app's sink. Three Chromium fixture checks and `collectorCheck` cover B12 item maps, viewport binding, column types and the delivery receipt. |

## Verification

The code at `f08fafb03f8b5f1538d18e755924f1bc2284780b` passed these checks.

- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` passed. Both new GeckoView tests are in the sample test APK. The fixture runner is debug-only.
- `node --test --test-concurrency=1 tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs` passed all 49 tests. The inherited sandboxed-frame input check failed once during an earlier parallel run and passed on the serial reruns.
- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain :browser-core:lintRelease` passed. `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` measured 217,022,528 bytes against the 238,261,788-byte limit.
- The local gate passed all 34 changed paths above the stacked bases. The existing `pr-gate` covers JVM tests and lint. The existing `full-e2e` covers the API 35 device suite and APK budget.

Device tests not runnable here (no KVM). A dry run scheduled both the sample and browser-core instrumentation tasks.

## Self-review

The continuation's first round found that a B11 read restriction could stop review before the known checkout URL triggered handoff. The fix checks the bound URL before requesting a page map and preserves B11 permission checks for DOM reads. The second round verified that fix and the two device regressions. Earlier BF4 self-reviews fixed preflight audit records and Watch's stylesheet precedence.

## Remaining

B11 fixes mail sending and account creation to Block. The trap plan calls for Ask and needs Control to reconcile the requirements. The legacy Gecko seat and pop-up handling require changes outside BF4's scope for live classifier integration. Device results for the full paired trap matrix remain pending.

Waiting for base: #11, #12
