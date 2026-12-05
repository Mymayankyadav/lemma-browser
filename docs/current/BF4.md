# BF4 · Classifier and trap suite, Watch, Collector

PR #15 continues the BF4 branch from BF2 (#11) and BF3 (#12). The stacked merge preserves the fixture server routes from both bases.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | The classified runner checks live prepared targets and reviews the bound document before the first step and after applied steps. The paired fixture suites check 22 cases against the classifier and the network listener independently. |
| [B17](B17.md) | Watch applies four view operations and owner's saved filters before first paint. `watchViewTest` covers the three result-page structures, delayed settings, hydration, long lists, the Show chip and the closed command schema. |
| [B19](B19.md) | Collector validates up to 500 typed rows and sends an untrusted draft to the app's sink. `collectionFixtureTest` and `collectorCheck` cover redacted B12 item maps, viewport binding, column checks and the delivery receipt. |

## Verification

The code at `3d5cf1a3ef315427357fe2e8c291c94772c0ac26` passed these checks.

- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` passed. The review-pause audit regression, 22 paired trap cases, seven Watch checks, three Collector fixture checks and Collector JVM checks passed.
- `node --test --test-concurrency=2 tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs` passed all 49 tests on the same affected Node sources.
- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain :browser-core:lintRelease` passed. `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` measured 217,004,852 bytes against the 238,261,788-byte limit.
- The local gate passed all 28 changed paths above the stacked bases. The debug AAR packages the Watch extension with the shared B12 scripts.

Device tests not runnable here (no KVM). The Android test APKs assembled. The earlier API 35 run reported guard installation timeouts on BF4 and on the inherited stack, plus lifecycle and Gecko startup failures in the sample.

## Self-review

Two independent review rounds covered the effective bundle diff. The first found missing preflight audit records and author CSS overriding Watch. The fixes audit the requested action before returning a stopped preflight result and load Watch CSS at Gecko's user origin. The second verified both fixes.

## Remaining

B16 still needs a Control decision on the trap plan's Ask outcomes for mail sending and account creation, which B11 fixes to Block. The live Gecko seat needs to adopt the classified runner and handle sign-in pop-ups within the session. The paired local suite exercises synthetic request events. The corresponding live Gecko attribution and handoff outcomes still need verification.

Waiting for base: #11, #12
