# BF1 · Browser shell

Completed in the existing PR #14 on `task/BF1-browser-shell` by `chat-731842#m9q2`. All six members remain together, in the required order: B8, B9, B10, B18a, B21, B18b. The branch includes B7 and main at `b24d2581b961d550541a033d9d4619e52f601de6`.

## API 35 Ask repair

The provider fixture displayed both Ask choices for `Orchids & café?`. Android 15 focuses a button before delivering an accessibility click. Leaving the editor cleared the draft before either the provider or the attached chat could receive it. The editor now keeps its draft while an Ask button has focus. Successful delivery ends editing, and a failed send leaves the same question available to retry.

`testB18FailedAskKeepsTheOwnersDraft` also checks the draft immediately after keyboard focus moves to Send. The provider, attached-answer, retry and full-screen fixtures exercise the actual clicks and their effects. The B9 app-link, download and HTTP-auth fixtures select the native dialog buttons by their displayed all-caps labels and button class.

On API 35, the B9 download fixture waits for window focus after each dialog before activating the next link. It checks cancellation, confirmation, and the bytes in Downloads. The B3 loopback probe alternates its two documents after typing so subsequent gestures start on a fresh navigation. It still checks the visible target bounds, trusted input, and stale-layout and editor refusals.

## Earlier verification repair

The failed `3ec4eab` CI job stopped at `:browser-shell:javaPreCompileDebug` because strict verification lacked `com.google.guava:guava-parent:33.2.1-jre`. The published dependency chain is Room compiler 2.7.2 → Room compiler processing 2.7.2 → Guava 33.2.1-jre → its parent POM.

Reviewer commit `9a7235a5dc98fa3390a30facc9947eb442d9a724` arrived before this continuation began. This round preserves its checksum, absolute-hostname, media-control, fixture-duration and job-cancellation fixes. The parent POM's downloaded bytes independently match the committed SHA-256, `9095f6d8ee3765950207510785830cc2280e781067915fa99cfe1740d4865c14`.

Control's latest 6 December verification note was reread and followed. After clearing the affected parsed dependency metadata, the original head reproduces CI's single missing-POM failure. The requested checksum regeneration succeeds and leaves the corrected manifest byte-for-byte unchanged: 1,295 artifact entries, including all 1,217 base entries and 78 additions associated with the permitted dependencies. Verification settings are unchanged; no new dependency was added.

`RoomCompilerVerificationTest` now requires metadata verification and the Room compiler/Guava parent pins without artifact trust exemptions. It fails on the original manifest specifically for the missing parent and passes on the corrected manifest. The actual strict Gradle annotation-processor task also passes with the affected cached metadata cleared and task execution forced.

Fresh self-review found one remaining navigation regression: Go on a valid single-label host such as `intranet` could send it to an attached chat. Go and Enter now preserve the base browser's address handling, while the explicit Ask buttons still offer the same words as questions. Routing tests cover both intents, ordinary sentences and credential rejection.

## Integration and boundaries

The approved integration paths wire the feature source sets/resources, Room runtime and processor, toolbar entry points, Gecko callbacks, Android declarations, Autofill and full-screen/PiP lifecycle into the sample app. Room runtime is exposed to consumers of the public database API. The phone-facing seams are `ManualTabView.setAttachedAskChat` and `setKeptMemorySink`.

The previous builder reconstructed the approved integration because its predecessor's saved patch was unavailable. This continuation preserves that integrated implementation. Control permits the plan's `say` field until OS-F3 publishes the canonical contract. No flag is added, as BF1 directs.

## Every member's Done and evidence

| Member | Implemented behavior | Verification |
| --- | --- | --- |
| [B8](B8.md) | Room stores personal history and bookmarks. Address suggestions, history search and clearing preserve bookmarks. Repeated successful loads create distinct visits; redirects retain the final address without stale titles. Private tabs never create the store. | `HistoryStoreTest`, `HistoryVisitsTest`, `testB8RoomDaoSearchSuggestBookmarkAndClear`, `testB8PrivateTabsNeverReachPersonalHistory`, and the new `RoomCompilerVerificationTest`. |
| [B9](B9.md) | Confirmed response streams save in system Downloads. Native file/camera, date/time, colour, masked HTTP-auth and permission prompts are wired. Personal playback has a media notification and declared foreground service, including fallback to a still-playing tab. Full screen and PiP restore the shell; app links require confirmation. | Per-prompt synthetic pages and auth/download/audio routes; `FixtureServerTest`; 13 `BrowserFeaturesTest` cases including service type, permissions and picker bounds. Device cases cover Downloads bytes, app links, masked auth, re-prompting, calendar/locale cases and background notification state. |
| [B10](B10.md) | Personal webpage filling is handed to Android Autofill. The address field and private views opt out before binding. Lemma has no password store, credential delegate or password logging. | `testB10PersonalGeckoViewUsesAndroidAutofill` checks the live delegate and username/password virtual nodes. The member note supplies the POCO checklist for Google Password Manager and Bitwarden using a synthetic login. |
| [B18a](B18a.md) | Questions offer Claude and ChatGPT and open encoded editable drafts. Go/Enter and history suggestions navigate valid addresses, including single-label hosts. Explicit Ask remains available for ambiguous words. Credential-bearing addresses are rejected. | `AskRoutingTest` covers Go versus explicit Ask, addresses, provider encoding and credential rejection. `testB18AskProvidersScreenshot` checks the visible choices and actual outgoing intents/draft text. |
| [B21](B21.md) | A persisted weekly on-device job reads personal video channels/titles, repeated searches and categorized sites. The owner chooses categories. Proposals enter a local inbox through `MemorySink`; only an explicitly kept summary reaches `KeptMemorySink`. | Four `MemorySignalsTest` cases exercise synthetic history, categories, rejection/retry and the privacy boundary: no raw history rows, identifiers, URLs or timestamps enter the delivery payload. |
| [B18b](B18b.md) | Attached questions become `owner_message`; `say` answers display sources, Pin and Copy. Pins persist locally, detach discards late replies, failed sends keep the draft and full-screen replies appear on exit. Go on a valid address navigates; the explicit attached-Ask button sends one-word questions. | Routing/event/source assertions and fake-transport device cases cover the panel screenshot, source labels, Copy, repeated Pin, detach, failed sends, subscription recovery and full-screen delivery. |

The bundle excludes sync, website push notifications, a Lemma password store, paid API mode and cloud processing of history.

## Validation in this round

The final build and test runs used JDK 21, one worker and strict dependency verification. Local runtime setup was completed before the successful final runs.

- On untouched `3ec4eab`, `./gradlew --no-daemon --dependency-verification strict :browser-shell:javaPreCompileDebug` — reproduced the expected missing Guava parent-POM failure, identical to CI.
- Isolated `RoomCompilerVerificationTest` — failed on the original XML solely for that absent pin; passed on the corrected XML. The snapshots differ only by the parent-POM component.
- `./gradlew --no-daemon --max-workers=1 --info --write-verification-metadata sha256 help :browser-shell:javaPreCompileDebug` — passed. The regenerated manifest is byte-identical to the reviewed version; no unrelated entries were added.
- `./gradlew --no-daemon --max-workers=1 --dependency-verification strict --rerun-tasks :browser-shell:javaPreCompileDebug` — passed after clearing the affected parsed Room/Guava metadata.
- The exact `pr-gate` task set, `./gradlew --no-daemon --max-workers=1 --dependency-verification strict :testing:check :testing:jar :browser-core:assembleDebug :sample:assembleDebug :sample:assembleDebugAndroidTest :sample:testDebugUnitTest :browser-core:lintDebug :sample:lintDebug` — passed, 177 tasks executed. Both debug APKs built; fixture-server, policy/schema, sample JVM tests and lint passed.
- `./gradlew --no-daemon --max-workers=1 --dependency-verification strict test lint` — passed. 104 JVM test executions: shell 40 debug + 40 release and sample 12 debug + 12 release; zero failures, errors or skips. Lint has zero errors, six shell warnings and five sample warnings.
- `node --test scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs` — all 19 passed.
- The repository's `evaluateGate` with the current published BF1 board entry accepts all 65 changed paths; no failures. The remote scope gate also passed on the code push.
- `git diff --check origin/main` — passed.

The compiled instrumentation APK contains all 14 BF1 device cases. **device tests not runnable here (no KVM)**; the required `full-e2e` workflow supplies device execution after review. The POCO checklist is supplied and was not executed here. Synthetic provider-intent tests do not claim a live-provider account test.

## Independent self-review

Self-review: 2 rounds, by `bf1_self_review` (GPT-6.2 Sol Max), findings fixed: preserve single-label address navigation on Go/Enter while retaining explicit Ask. The fresh non-author reviewer read the full PR diff, every member specification and current note, the newest Control note, and the regression/build/test evidence. No blocking findings remain.

All three requested GPT-6.2 Sol Max subagents participated: `bf1_dependency_audit` checked the dependency closure, manifest preservation and B8–B10; `bf1_regression` added the regression tests and routing fix and audited B18a/B21/B18b; `bf1_self_review` performed the independent review and fix/validation recheck.

## Completion

Nothing left.
