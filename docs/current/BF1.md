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

The previous continuation's seven-file integration dry run passed `./gradlew --dependency-verification strict --rerun-tasks test lint :sample:assembleDebug :sample:assembleDebugAndroidTest :testing:check`, with 90 JVM test runs, fixture and rule checks, lint and both debug APKs. Its instrumentation APK contained all 12 BF1 device cases. Its strict arm64 release train and APK budget passed at 216,809,977 bytes against 238,261,788 bytes. Device tests not runnable here (no KVM).

Control published the seven production wiring paths and Room/Gecko dependencies on 6 December 2026 at 06:25 UTC. The published task board includes those approvals. Control also permits the plan's `say` field until OS-F3 publishes its canonical contract.

Continuation agent: `chat-899944#7xn9`. This continuation is restoring the approved integration, auditing all six members with three GPT-6.2 Sol Max subagents, and repeating the build, tests, and independent self-review before Ready. The standalone patch named by the prior hand-off is absent from this checkout and the PR attachments; the integration is reconstructed from the existing member code and fixtures. All 19 gate and merge-rule tests pass in this session. Full validation is in progress.
