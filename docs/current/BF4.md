# BF4 · Classifier and trap suite, Watch, Collector

PR #15 contains the BF2 head `38d4aa5ce288e9f89fee4c8a52e1a0a4ae74d620` and BF3 head `f1d6bf8ee451a43306f41fc8160258ba3b30eba6`. The BF2 head includes B22's passkey rule changes.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | The classifier checks prepared targets, planned and held requests, and the bound review page. The 22 paired local cases exercise the classifier and B13 listener. The regression tests verify that B22-protected actions stay blocked, a changed cart endpoint is rejected, and a matching held cart request reaches ordinary owner approval. Two GeckoView review cases compile into the API 35 suite. |
| [B17](B17.md) | Watch applies all four view operations and saved filters before the first results paint. Seven checks cover the three supported layouts, delayed settings, hydration, long lists, Show and the closed command schema. |
| [B19](B19.md) | Collector checks up to 500 typed rows and hands one untrusted draft to the app's sink. Three Chromium fixture checks and `collectorCheck` cover redacted item maps, viewport binding, column types and the app receipt. |

## Verification

The code at `6473443f2bc3231a954262c25f12927937e89843` passed these checks.

- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` passed.
- `node --test --test-concurrency=1 tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs` passed all 53 tests.
- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain :browser-core:lintRelease` passed. `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` measured 217,029,020 bytes against the 238,261,788-byte limit.
- The local gate passed all 34 BF4 paths above the stacked bases. The 59 paths outside BF4 when compared with `main` are inherited. Existing `pr-gate` and `full-e2e` cover JVM tests, lint, API 35 and the arm64 budget.

Device tests not runnable here (no KVM). The instrumentation APKs assembled.

## Self-review

Three fresh reviews covered the continuation. The initial B22 regression test showed that the legacy classifier treated deletion as an ordinary form approval. The first review found that a trusted planned request also had to be classified before input. The second found that the captured cart context needed to preserve its exact endpoint to reach the owner sheet. Regression tests failed before each repair and passed after it. The third review confirmed the final behavior.

## Remaining

B22 supersedes the original trap plan's ordinary Ask expectations for sending, account creation and deletion. Step-bound approvals belong to B25 and are blocked by the current BF4 runner until the verifier is integrated. The legacy Gecko seat, pop-up handling and non-web-link preflight need scope changes for live classifier integration. GeckoView execution of the full paired trap matrix remains unverified. [B25 approval sheet](https://github.com/Mymayankyadav/lemma-browser/pull/19)

Waiting for base: #11, #12
