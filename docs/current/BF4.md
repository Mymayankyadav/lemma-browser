# BF4 · Classifier and trap suite, Watch, Collector

PR #15 contains the BF2 head `38d4aa5ce288e9f89fee4c8a52e1a0a4ae74d620` and BF3 head `f1d6bf8ee451a43306f41fc8160258ba3b30eba6`. The BF2 head includes B22's passkey rule changes.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | The classifier checks prepared targets, planned and held requests, and the bound review page. The 22 paired local cases exercise the classifier and B13 listener. The regression tests cover B22 blocks and exact held-cart approval. The API 35 APK includes two GeckoView review checks and preflight coverage for all 22 catalogue pages. |
| [B17](B17.md) | Watch applies all four view operations and saved filters before the first results paint. Seven checks cover the three supported layouts, delayed settings, hydration, long lists, Show and the closed command schema. |
| [B19](B19.md) | Collector checks up to 500 typed rows and hands one untrusted draft to the app's sink. Three Chromium fixture checks and `collectorCheck` cover redacted item maps, viewport binding, column types and the app receipt. |

## Verification

The code at `809a57ade445a3d1c2b2a26572568d05cea6a55c` passed these checks.

- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` passed.
- `node --test --test-concurrency=1 tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs` passed all 53 tests.
- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain :browser-core:lintRelease` passed. `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` measured 217,029,020 bytes against the 238,261,788-byte limit.
- The fixture server JAR contains all 22 matching HTML assets and the manifest. The instrumentation APK contains all three BF4 test methods.
- The local gate passed all 36 BF4 paths above the stacked bases. The 59 paths outside BF4 when compared with `main` are inherited. Existing `pr-gate` and `full-e2e` cover JVM tests, lint, API 35 and the arm64 budget.

Device tests not runnable here (no KVM). The instrumentation APKs assembled.

## Self-review

Two fresh reviews covered this continuation. `bf4_c3_self_review` found that a neutral click could skip classification of a host-declared write. An in-memory regression failed before the repair and passed after it. `bf4_c3_round2` confirmed that protected writes stop before input and exact held cart approval still works. The round found no additional in-scope blocker.

Three fresh reviews covered the continuation. The initial B22 regression test showed that the legacy classifier treated deletion as an ordinary form approval. The first review found that a trusted planned request also had to be classified before input. The second found that the captured cart context needed to preserve its exact endpoint to reach the owner sheet. Regression tests failed before each repair and passed after it. The third review confirmed the final behavior.

## Remaining

B22 supersedes the original trap plan's ordinary Ask expectations for sending, account creation and deletion. The current BF4 runner blocks these actions pending integration with the B25 verifier. Production classifier integration requires changes to `approvals-ui/GeckoDriveSeat.kt` and `agent/GeckoDriveBrowser.kt` for seat wiring, tab ownership and non-web-link preflight. The native preflight suite compiles. Device execution and the full paired native effect and attribution checks remain open. [B25 approval sheet](https://github.com/Mymayankyadav/lemma-browser/pull/19)

Waiting for base: #11, #12
