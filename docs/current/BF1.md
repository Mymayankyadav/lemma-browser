# BF1 · Browser shell

The six feature changes and their tests share PR #14. The branch includes `main` at `b24d2581b961d550541a033d9d4619e52f601de6` and B7’s final probe repair.

| Member | Behavior and verification |
| --- | --- |
| [B8](B8.md) | Room visits and bookmarks, address suggestions, history search and clear. The DAO test uses Room’s generated queries and the private-tab fixture checks the personal database. |
| [B9](B9.md) | Downloads, file and camera pickers, date and colour prompts, HTTP auth, site permissions, media, full screen, picture-in-picture, and app-link confirmation. `FixtureServerTest` checks the prompt routes and `BrowserFeaturesTest` covers the media service declaration, picker bounds and intervals, and same-origin content permission matching. The device suite includes ISO date selection, app-link and download confirmation, and masked HTTP auth. |
| [B10](B10.md) | Gecko uses Android Autofill for personal web forms. The Android fixture covers the bridge and the POCO checklist covers the two providers. |
| [B18a](B18a.md) | Address and question routing, with Claude and ChatGPT draft links. `AskRoutingTest` covers encoding, credential-bearing URL rejection and intranet addresses. The provider screenshot case is in the device suite. |
| [B21](B21.md) | A weekly Android job proposes chosen categories from personal history in a local inbox. `MemorySignalsTest` checks synthetic history, category changes and the privacy boundary at Keep. |
| [B18b](B18b.md) | The attachment sends `owner_message` and displays `say` with sources, Pin and Copy. The fake-transport device cases cover the panel screenshot, Copy, Pin, detach, failed sends, subscription recovery and replies arriving during full screen. |

The seven-file integration passed `./gradlew --dependency-verification strict --rerun-tasks test lint :sample:assembleDebug :sample:assembleDebugAndroidTest :testing:check`, with 90 JVM test runs, fixture and rule checks, lint and both debug APKs. The instrumentation APK contains all 12 BF1 device cases. The strict arm64 release train and APK budget passed at 216,809,977 bytes against 238,261,788 bytes. All 19 gate and merge rule tests passed. Device tests not runnable here (no KVM).

Ready requires Control to add the seven production wiring paths and declare the Room and Gecko build dependencies. On the scoped PR branch, `:testing:check` passes and `:browser-shell:testDebugUnitTest` fails to resolve the feature classes until the source-set wiring lands. The saved integration patch applies cleanly to the scoped branch. Core’s published browser-step schema and fixtures still omit `say`. The current OS-F3 relay validates actions against that schema and has no `say` route. The fake transport follows the Control plan’s `say` field pending the canonical contract.
