# BF1 · Browser shell

BF1 starts from B7. The six feature changes and their tests share one pull request.

| Member | Behavior and verification |
| --- | --- |
| [B8](B8.md) | Room visits and bookmarks, address suggestions, history search and clear. The DAO test uses Room’s generated queries and the private-tab fixture checks the personal database. |
| [B9](B9.md) | Downloads, file and camera pickers, date and colour prompts, HTTP auth, site permissions, media, full screen, picture-in-picture, and app-link confirmation. Host fixtures, manifest assertions, and owner-dialog instrumentation cover the paths. |
| [B10](B10.md) | Gecko uses Android Autofill for personal web forms. The Android fixture covers the bridge and the POCO checklist covers the two providers. |
| [B18a](B18a.md) | Address and question routing, with Claude and ChatGPT draft links. The host tests exercise encoding and the device test captures the provider controls. |
| [B21](B21.md) | A weekly Android job proposes chosen categories from personal history in a local inbox. Synthetic-history tests check the signals and the privacy boundary at Keep. |
| [B18b](B18b.md) | The attachment receives `owner_message` and displays `say` with sources, Pin and Copy. The fake transport tests snapshot the panel, check copy and pin, and exercise detach and retry. |

In the local integration worktree, strict Gradle unit tests, lint, the fixture server checks, and the debug app and instrumentation APK builds passed. The arm64 release passed the B2 APK budget. Device tests not runnable here (no KVM).

The BF1 gate excludes seven wiring files and lists no Room dependency. Control needs to approve and add those paths and the dependency coordinates. The working integration diff is preserved locally. The published core schema and fixtures omit `say`; the typed phone seam uses the control plan’s `say` field pending confirmation of the canonical fixture. BF1 also waits for B7 (#8) to merge.
