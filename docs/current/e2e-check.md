## Emulator check before review (`e2e-check` label)

Rules `rules:` PR, Mayank, 6 Dec 2026.

Why: Codex and chat environments cannot boot an emulator (no KVM). The fixture instrumentation therefore first ran after the approvals, in the merge bot's `full-e2e`. BF2's four emulator failures surfaced only after three approvals, and the fix then needed a new review round.

What exists now:
- `.github/workflows/e2e-check-label.yml`: when the `e2e-check` label is added to a PR from this repository, the workflow removes the label and dispatches `full-e2e.yml` from the default branch for the PR's head commit. It never checks out PR code.
- PR body line `Emulator tests: FixtureTest#testName, OtherTest`: classes or class#method names, comma-separated. A bare class name means `org.lemma.browser.sample.<name>`. Only those tests run. The APK budget is skipped and the run posts the commit status `e2e-check`, never `full-e2e`. The merge bot is not woken.
- No such line: the whole `full-e2e` run on the head, the same as the merge bot's run. It posts `full-e2e`, so for that head the merge bot accepts the result and starts no second run. A failure stays a failure until a new push.
- `full-e2e.yml`: new optional `tests` input. A filtered run has its own concurrency group, so it never cancels the merge bot's run. The jobs that run PR code now have read-only `contents` permission.

Nothing else in the merge rules changes: the final `full-e2e` on the approved head is still required.

Fix (6 Dec 2026, BF2's first check): the class filter is a build-wide Gradle property, and running `:sample:connectedDebugAndroidTest` also ran browser-core's test APK. That APK has no sample classes, so it stopped with "Could not find test class" and no selected test ran. A filtered run now gives each test APK only its own classes: `org.lemma.browser.sample.*` goes to the sample APK (with `-x :browser-core:connectedDebugAndroidTest`), and any other class, such as `org.lemma.browser.guard.NetworkGuardDeviceTest`, goes to browser-core's. The result check fails when a requested class or method did not run. The full run is unchanged.
