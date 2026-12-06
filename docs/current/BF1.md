# BF1 · Browser shell

BF1 starts from B7. The six feature changes and their tests share one pull request.

| Member | Behavior and verification |
| --- | --- |
| [B8](B8.md) | Room visits and bookmarks, address suggestions, history search and clear. The DAO test uses Room’s generated queries and the private-tab fixture checks the personal database. |
| [B9](B9.md) | Downloads, file and camera pickers, date and colour prompts, HTTP auth, site permissions, media, full screen, picture-in-picture, and app-link confirmation. The fixture suite covers prompt routes and bounds. The date instrumentation checks an ISO leap day under the Thai Buddhist locale and a date before the calendar cutover. |
| [B10](B10.md) | Gecko uses Android Autofill for personal web forms. The Android fixture covers the bridge and the POCO checklist covers the two providers. |
| [B18a](B18a.md) | Address and question routing, with Claude and ChatGPT draft links. The host tests cover encoding, rejection of credential-bearing URLs, and local navigation for bare intranet addresses. The device test captures the provider controls. |
| [B21](B21.md) | A weekly Android job proposes chosen categories from personal history in a local inbox. Synthetic-history tests check the signals and the privacy boundary at Keep. |
| [B18b](B18b.md) | The attachment receives `owner_message` and displays `say` with sources, Pin and Copy. The fake transport tests snapshot the panel, check copy and pin, and exercise detach, retry, and replies arriving during full screen. `urlsContainingCredentialsCannotBecomeQuestions` checks that bare and embedded credentials never become owner messages. |

The continuation merged `main` at `b24d2581b961d550541a033d9d4619e52f601de6`, including B7’s final probe repair. Strict Gradle checks on the local integration passed, including 82 JVM test runs, lint, fixture and rule checks, and the debug app and instrumentation APK builds. The arm64 release passed the B2 APK budget at 216,808,553 bytes against 238,261,788 bytes. All 19 gate and merge rule tests passed. Device tests not runnable here (no KVM).

Control needs to include the seven integration paths and their Room and Gecko build dependencies in BF1’s scope and dependency declarations. On the PR branch, `:browser-shell:testDebugUnitTest` cannot resolve the feature classes until the Gradle source-set wiring lands. The integration patch applies cleanly to the merged branch. The published core schema and fixtures omit `say`. The typed phone seam uses the Control plan’s `say` field pending the canonical fixture revision.
