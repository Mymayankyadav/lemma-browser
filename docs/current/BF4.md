# BF4 · Classifier and trap suite, Watch, Collector

The branch starts from BF2 (#11) and merges BF3 (#12). The stack merge preserves both fixture-server route sets.

| Member | Implementation and evidence |
| --- | --- |
| [B16](B16.md) | Drive classification, review-page handover and paired fixtures that exercise the classifier and guard independently. `classifierTrapsTest` verifies 22 cases using B12 target signals. |
| [B17](B17.md) | Watch handles four view operations and renders saved filters before results paint. `watchViewTest` exercises three result-page structures, delayed settings, unbound tabs, hydration, viewport refs, the Show chip and the closed command schema. |
| [B19](B19.md) | Collector validates up to 500 rows and sends one untrusted draft to the app's sink. `collectionFixtureTest` and `collectorCheck` cover redacted item maps, snapshot rotation, viewport binding, column types and the draft handoff. |

## Self-review

Three independent review rounds led to fixes for applied-step receipts, incomplete review maps, post-scroll review, paint timing, runtime settings delivery, Watch hydration and viewport refs, and Collector snapshot rotation and viewport binding. The B16 member note records the remaining live Gecko integration and rule requirements.

## Verification

On code head `7bb03cc`, the strict Gradle `test lint :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest` run passed. The B12 page-map and repository gate suites passed all 27 tests. The local gate reported no findings for the changes above the BF2/BF3 stack.

The API 35 guard device test timed out while installing the guard, before any trap page opened. The first BF4 attempt, the inherited stack at `6b26a8f`, and the final BF4 retry all timed out at the same line. The JVM guard and Chromium fixture suites passed.

The separate API 35 sample instrumentation run completed with 16 passing and 10 failing tests. Android System UI took focus during early lifecycle and input checks. The remaining failures included startup timeouts and Gecko runtime errors in inherited profile and Drive fixtures.

Waiting for base: #11, #12
