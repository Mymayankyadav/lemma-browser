# BF1 · Browser shell

BF1 starts from B7. The six feature changes and their tests share one pull request.

| Member | Behavior and verification |
| --- | --- |
| [B8](B8.md) | Room visits and bookmarks, address suggestions, history search and clear. The DAO test uses Room’s generated queries and the private-tab fixture checks the personal database. |
| [B9](B9.md) | Downloads, file and camera pickers, date and colour prompts, HTTP auth, site permissions, media, full screen, picture-in-picture, and app-link confirmation. Host fixtures, including date and time bounds, manifest assertions, and owner-dialog instrumentation cover the paths. |
| [B10](B10.md) | Gecko uses Android Autofill for personal web forms. The Android fixture covers the bridge and the POCO checklist covers the two providers. |
| [B18a](B18a.md) | Address and question routing, with Claude and ChatGPT draft links. The host tests cover encoding, rejection of credential-bearing URLs, and local navigation for bare intranet addresses. The device test captures the provider controls. |
| [B21](B21.md) | A weekly Android job proposes chosen categories from personal history in a local inbox. Synthetic-history tests check the signals and the privacy boundary at Keep. |
| [B18b](B18b.md) | The attachment receives `owner_message` and displays `say` with sources, Pin and Copy. The fake transport tests snapshot the panel, check copy and pin, and exercise detach, retry, and replies arriving during full screen. `urlsContainingCredentialsCannotBecomeQuestions` checks that bare and embedded credentials never become owner messages. |

The continuation merged B7 head `8ce057fe3c52508eb55742db89cc3e3488bc0387`, including the viewport and probe fixtures. Strict Gradle checks on the local integration passed, including 76 JVM test runs, lint, fixture checks, and the debug app and instrumentation APK builds. The arm64 release passed the B2 APK budget at 216,806,585 bytes against 238,261,788 bytes. Device tests not runnable here (no KVM).

The BF1 gate excludes seven wiring files and lists no Room dependency. On the PR branch, `:browser-shell:testDebugUnitTest` cannot resolve the feature classes until the Gradle source-set wiring lands. The working integration diff is preserved locally. The published core schema and fixtures omit `say`. The typed phone seam uses the Control plan’s `say` field pending confirmation of the canonical fixture. BF1 waits for B7 (#8) to merge.
