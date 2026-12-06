# BF1 · Browser shell

Completed in PR #14 on `task/BF1-browser-shell` by `chat-899944#7xn9`. All six members remain in this one PR, in order: B8, B9, B10, B18a, B21, B18b. The branch includes merged B7 and main at `b24d2581b961d550541a033d9d4619e52f601de6`.

## Strict verification continuation · 6 December 2026

`chat-731842#m9q2` continues this same PR after reading Control's 08:20 UTC note and the full `R-BF1-3ec4eab-1` verdict. The starting head is the reviewer's `9a7235a5dc98fa3390a30facc9947eb442d9a724`; its behavior fixes and missing Guava parent-POM checksum are preserved.

The failed `unit-lint` job on `3ec4eab` identified one unverified artifact in `:browser-shell:debugAnnotationProcessorClasspath`: `com.google.guava:guava-parent:33.2.1-jre`. This is a transitive parent POM of the approved Room compiler. This continuation will verify resolution with fresh Gradle metadata, add a regression test, and rerun the gate's exact build, unit and lint tasks before posting a new Ready. The validation below records the preceding builder round until those results are replaced.

## Integration

Control's 6 December 2026, 06:25 UTC note and published task board approve the seven integration paths and Room 2.7.2 / pinned GeckoView dependencies. The source sets, resources, Room processor/schema output, toolbar entry points, Gecko callbacks, manifest services and permissions, Android Autofill, and full-screen/PiP lifecycle are now wired into the actual sample application. Room runtime is exposed to consumers of the public Room database API. The optional phone seams are `ManualTabView.setAttachedAskChat` and `setKeptMemorySink`.

The standalone `BF1-integration.patch` named in the previous hand-off was absent from the checkout, workspace and PR attachments. This continuation reconstructed the approved seven-file integration from the existing member implementation and fixtures; it does not claim to have applied the unavailable patch byte for byte.

Control expressly permits the plan's `say` field until OS-F3 publishes the canonical contract. BF1 retains that field behind the small phone-facing transport. No flag is added, as the bundle specification directs.

## Every member's Done and evidence

| Member | Implemented behavior | Verification |
| --- | --- | --- |
| [B8](B8.md) | Room stores personal history and bookmarks separately. The address bar suggests matching entries; history supports search and clear while preserving bookmarks. Successful repeated loads create distinct visits, redirect handling keeps the final address, and stale titles are not inherited. Private tabs never create the store. | `HistoryStoreTest`, `HistoryVisitsTest`, the isolated generated-Room-DAO case `testB8RoomDaoSearchSuggestBookmarkAndClear`, and `testB8PrivateTabsNeverReachPersonalHistory`. All seven annotated DAO queries were also checked against host SQLite. |
| [B9](B9.md) | Confirmed Gecko response streams save in system Downloads. The shell supplies file and camera pickers, date/time and colour controls, masked HTTP auth, and site/Android permission prompts. Dismissing permission leaves a later prompt possible. Personal playback has a media notification and foreground service; full screen and PiP restore the shell correctly. App links require confirmation. | Packaged synthetic pages for each prompt plus auth/download/audio routes; `FixtureServerTest`; `BrowserFeaturesTest` for picker bounds, permissions and the `mediaPlayback` service type. Device cases verify saved Downloads bytes, app-link confirmation, masked auth, permission re-prompting, and ISO dates under Buddhist locale and before the calendar cutover. |
| [B10](B10.md) | Personal webpage filling is handed to Android Autofill. The address field and private views opt out before the Gecko session is bound. Lemma adds no password database, credential delegate or password logging. | `testB10PersonalGeckoViewUsesAndroidAutofill` checks the live session delegate and username/password virtual nodes. The member note contains the POCO checklist for Google Password Manager and Bitwarden using a synthetic login. |
| [B18a](B18a.md) | Addresses navigate normally. Questions offer Ask Claude and Ask ChatGPT and open editable drafts containing the encoded text. Credential-bearing addresses are rejected. | `AskRoutingTest` covers classification, local addresses, encoding and rejected credentials. `testB18AskProvidersScreenshot` captures the choices and intercepts both outgoing browsable intents to verify destination and decoded draft text. |
| [B21](B21.md) | A persisted weekly on-device job reads personal video channels/titles, repeated searches and categorized sites. The owner chooses categories. Proposals enter the local inbox through `MemorySink`; only an explicitly kept summary reaches `KeptMemorySink`. | Four `MemorySignalsTest` cases exercise synthetic history, channel URL variants, category changes, reject/retry behavior and the privacy boundary: no history rows reach the delivery interface. |
| [B18b](B18b.md) | An attached chat sends typed questions as `owner_message` and displays `say` answers with sources, Pin and Copy. Pins persist locally; detach discards late replies; failed sends preserve the draft. Replies during full screen appear after exit. | `AskRoutingTest` verifies event shape and safe sources. Fake-transport device cases cover the answer screenshot, source labels, Copy, repeated Pin, detach, failed send, subscription recovery and full-screen reply delivery. |

The bundle excludes sync, website push notifications, a Lemma password store, paid API mode and cloud processing of history, as the member specifications require.

## Validation on this continuation

All Gradle checks use strict dependency verification. Local resource limits required sequential Gradle runs, a larger heap with two JVM processors for the release bytecode merge, and cleanup of generated build data. Identical native intermediate copies were deduplicated to fit packaging. All 36 source-cache hashes and the 12 packaged arm64 Gecko libraries were verified afterward, and all 72 temporary generated hardlinks were removed. No source test failed. The final aggregate command reuses the successful test outputs.

- `./gradlew --dependency-verification strict test :testing:check :sample:assembleDebug :sample:assembleDebugAndroidTest` — passed; the application and instrumentation APKs built. There are 98 JVM test executions: shell debug/release 38 each and sample debug/release 11 each; zero failures, errors or skips. Fixture-server, rule-engine and schema checks pass.
- `./gradlew --dependency-verification strict lint` — passed. Core has no lint findings; shell has six warnings and sample has five warnings, with no errors.
- `./gradlew --dependency-verification strict -Pb2Shell :sample:assembleRelease :sample:checkB2ReleaseTrain` — passed, including release lint and the pinned Mozilla/Gecko release train.
- `python3 spikes/b2/check_apk_size.py sample/build/outputs/apk/release/sample-release-unsigned.apk` — passed: 216,826,361 bytes against 238,261,788 bytes (21,435,427 bytes spare); arm64-v8a only.
- `node --test scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs` — all 19 tests passed.
- The repository's `evaluateGate` against the published Control board passes for all 64 changed paths. The only advisory identifies the explicitly approved dependencies.
- The verification XML preserves all 1,217 existing artifact entries and its settings. All 77 newly recorded SHA-256 values were independently matched to resolved artifact bytes; every added coordinate traces to approved Room or pinned GeckoView.
- `git diff --check origin/main` — passed.

The instrumentation APK was built and its DEX contains all 13 BF1 device cases. **device tests not runnable here (no KVM)**. The repository's `full-e2e` runs those device cases on the approved head. The POCO checklist is supplied; it was not executed in this environment. Synthetic provider-intent checks do not claim a live-provider account test.

## Independent self-review

Three passes by non-author `bf1_self_review` (GPT-6.2 Sol Max): full bundle review, fix recheck, and final metadata recheck. Blocking findings fixed:

1. Expose Room runtime to the sample's DAO instrumentation compile classpath.
2. Record repeated successful navigations to the same address without inheriting stale titles.
3. Keep dismissed or hidden content-permission requests eligible for a later owner decision.

The final source review at `8c6d8eb3a06dac8c78d7d66162a4c568fc8388c3` found no blocking findings. The final follow-up changes only this completion note.

## Completion

Nothing left.
