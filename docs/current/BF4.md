# BF4 · Classifier and trap suite, Watch, Collector

PR #15 merges `main` at `360cf7d`, which includes BF2 (#11) and BF3 (#12). The fixture server retains the inherited B7, BF2 and BF4 checks. The diff against `main` covers 37 BF4 paths.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | The classifier checks prepared targets, planned and held requests, and the bound review page. Twenty-two paired synthetic cases check classifier decisions and guard denial audits. Eighteen guard queries match B13's Kotlin host rules. Review reads use B11 authorization and B12 post-guard validation. A separate regression checks that an initial navigation still reaches its own owner prompt when the page read requires approval. The four GeckoView tests cover guarded review handoff, checkout URL handoff, read denial, preflight on all 22 catalogue pages, and no-dispatch runner outcomes and tab audits on the 20 web cases. |
| [B17](B17.md) | Watch applies all four view operations and saved filters before the first results paint. Nine Chromium checks cover the three layouts, Show, the closed command schema, the initial request during settings load and stale maps after pause. One GeckoView fixture checks the saved-filter message bundle. |
| [B19](B19.md) | Collector checks up to 500 typed rows and hands one untrusted draft to the app's sink. Three Chromium fixture checks and `collectorCheck` cover redacted item maps, viewport binding, column types and the app receipt. |

## Verification

- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` passed. The fixture server JAR contains the 22 catalogue pages and manifest. The sample instrumentation APK includes all five BF4 test methods.
- `node --test --test-concurrency=1 tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs` passed 117 of 122 tests on Chromium 156. The same five B12 paint tests fail on unmodified `main` at `360cf7d` and are recorded in [BF2](BF2.md). They cover backdrop filtering, the top layer, selection, screenshot proof and same-color paint.
- `./gradlew --offline --dependency-verification strict --max-workers=3 --console=plain -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain :browser-core:lintRelease` passed. `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` measured 217,322,357 bytes against the 238,261,788-byte budget.
- The local scope gate passed against the published BF4 scope and merged `main`. The existing `pr-gate` covers JVM tests and lint. `full-e2e` covers API 35 instrumentation and the arm64 size budget.

Device tests not runnable here (no KVM). PR #15 tracks the hosted API 35 result for its exact head.

## Self-review

The first fresh review against merged `main` found two issues. The B16 preflight withheld an independent navigation's own approval when B11 required approval for the starting page's read. B17 discarded the first request if it arrived before settings. Both regressions failed before their fixes and passed afterward.

The second review confirmed both fixes and the remaining B16 integration and coverage gaps below.

The next continuation expanded the native catalogue test. Its first review found that the frame route could trigger handoff from its name and that an exception could look like a policy block. The fixture now uses a neutral URL and the runner check requires the exact returned policy decision. A second fresh review confirmed both assertions and the non-web eligibility check.

## Remaining

B16 still needs integration with B25's signed dispatch and held-request verification for the actions covered by B22. The current classifier blocks those actions. Production seat wiring, pop-up tab ownership and non-web link classification need Control scope for `approvals-ui/GeckoDriveSeat.kt` and `agent/GeckoDriveBrowser.kt`. The paired native request transport and guard attribution checks remain open. [B25 approval sheet](https://github.com/Mymayankyadav/lemma-browser/pull/19)

## Current continuation

`chat-798143#h3h6` continues PR #15 from `6e539f147aedd6eab2ca73cf42ac27f9bd389c8d`. The current Control specs and every PR discussion/review were read before changes; no newer BF4/B16 Control note or review verdict is present. This round is completing B16 integration and native paired trap coverage, then re-verifying B17 and B19 in this same PR.
