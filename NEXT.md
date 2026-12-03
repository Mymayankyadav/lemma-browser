# Browser Kit development queue

Review critical failures and actionable findings first. Then consider dependency-ready items with disjoint scopes, after checking current claims in private coordination. Keep the foundation spikes independently auditable. Full B1 and B3 acceptance requires separately authorized validation on the target physical device. Hosted emulator evidence alone covers only the fixture cases. Keep device and account details private. Accept their relevant measurements before using them to unlock dependent work.

| Item | State | Entry requirements |
| --- | --- | --- |
| B1 | Draft · passive fixture evidence in #7 | B5. Locked and off-screen acceptance needs separately authorized validation |
| B2 | Merged · #2 | B5 |
| B3 | Draft · owned-view fixture evidence in #6 | B5. Compatibility outside fixtures requires separate approval |
| B4 | Draft · bounded fixture guard in #4 | B5. Owner guard acceptance remains open |
| B5 | Merged · #1 | Approved stack, dependencies and MPL-2.0 |
| B6 | Draft · runtime and profiles in #3 | B2. Owner acceptance of profile enforcement remains open |
| B7 | Draft · manual tab tray subset in #8 | B6 and explicit shell admission. Evaluate the stacked PR against its accepted parent |
| B8 | Blocked | Accepted B7 shell |
| B9 | Blocked | Accepted B7 shell |
| B10 | Blocked · restricted | Accepted B7 shell and separate review of the system autofill boundary |
| B11 | Draft · local rules and proposal tests in #5 | B5. Owner rule review and common-signature decision remain open |
| B12 | Fixture design only · restricted | Accepted B4 guard and explicit approval of the test-only permission scope |
| B13 | Blocked · restricted | Accepted B4 and B11, then Owner guard review |
| B14 | Blocked · restricted | Accepted B3, B11 and B12 |
| B15 | Blocked · restricted | B14 and Owner review of approval UI |
| B16 | Blocked · restricted | B12, B13 and Owner review of enforcement |
| B17 | Blocked | B12 |
| B18 | Blocked | B7 for the UI. Attached-session behavior and any external integration need separately authorized review |
| B19 | Blocked | B12 |
| B20 | Blocked · restricted | Accepted B6 and B13 |
| B21 | Blocked | B8 |

See [queue reconciliation](docs/current/queue-reconciliation.md) for the PR snapshot and current review gates.

## B1 Passive rendering lifecycle measurement

- **Acceptance** Quantify whether an off-screen Gecko session renders and runs fixture scripts, including screen-on behavior and the duration under lock where authorized. A passive unlocked emulator run establishes a narrower result.
- **Tests** Retain the experiment, lifecycle logs and measured intervals. Compare visible, backgrounded and locked states on the approved test route.
- **Scope** `spikes/b1/**` and measurement note. Excludes production runtime changes.

## B2 Compatible versions and APK size

- **Acceptance** Pin GeckoView and Android Components on the same compatible release train, record the module set and measured arm64 shell APK size, and keep 10% headroom in the size budget with dependency verification.
- **Tests** Produce the CI release-train validation and APK size report.
- **Scope** `spikes/b2/**`, dependency verification metadata and size evidence. Excludes feature code.

## B3 Owned-view input measurement

- **Acceptance** Measure tap, text, scrolling and selection on owned synthetic pages. Verify event provenance and distinguish fixture input from direct human input.
- **Tests** Use a page that records event properties and a hosted instrumentation run to check the measured outcomes.
- **Scope** `spikes/b3/**` and measurement note. Excludes the production step runner and external service exercises.

## B4 Request guard prototype

- **Acceptance** On loopback fixtures, measure the app-to-extension guard decision, require requests to fail closed when refused or unanswered, stop disallowed navigation and verify origin attribution, including worker-bound requests.
- **Tests** Use controlled fixtures for each rejection, timing, correlation and isolation case.
- **Scope** `spikes/b4/**` and guard measurement note. Excludes production per-site rules.

## B5 Build foundation

- **Acceptance** Provide a verified Gradle multi-module skeleton, sample, synthetic fixture server, CI and dependency-maintenance configuration. Retain the approved GeckoView and Android Components, Kotlin coroutines, Compose and Room choices and MPL-2.0.
- **Tests** Build and lint on a clean hosted runner. Verify guest fixture readiness and a real Gecko page title in emulator instrumentation.
- **Scope** Repository foundation and build evidence. Excludes browser features.

## B6 Runtime and profiles

- **Acceptance** One Gecko runtime owner maintains separate standard, private and isolated lookup contexts. Keep lookup isolation, stricter tracking protection in lookup contexts, HTTPS-first behavior and release debugging and telemetry disabled.
- **Tests** Verify cookie isolation and lookup profile restrictions. Record the limits of source checks and shared process trust.
- **Scope** `browser-core/**` and tests. Excludes shell UI.

## B7 Browser shell and tabs

- **Acceptance** Deliver the bottom address toolbar, tab tray, private tabs, pop-up return, tab restore, desktop-site control, reload, share and find. Preserve approved tab behavior. The existing PR covers the manual tab tray subset.
- **Tests** Exercise synthetic pop-up return, tab restore, manual tab selection and private tab isolation in hosted instrumentation.
- **Scope** `browser-shell/**` UI and tests. Excludes Ask routing.

## B8 History and bookmarks

- **Acceptance** Store history and bookmarks in Room. Support address suggestions, history search and clearing while excluding private visits from history.
- **Tests** Unit-test the data access layer and verify private-tab behavior in instrumentation.
- **Scope** Browser history and bookmark modules and tests. Excludes sync.

## B9 Downloads, prompts and media

- **Acceptance** Support downloads, file and camera pickers, date and color pickers, permission prompts, background audio, full screen and picture-in-picture. Confirm before opening app links.
- **Tests** Cover the prompt and media behavior with owned fixtures. Check declared foreground service types.
- **Scope** Browser shell feature modules and tests. Excludes website push notifications. Authentication prompt coverage stays within separately authorized synthetic testing.

## B10 System autofill boundary

- **Acceptance** Delegate filling to the operating system with no app-owned credential storage.
- **Tests** Use an approved synthetic autofill instrumentation fixture and record compatibility coverage limits.
- **Scope** Browser autofill handoff and tests. Excludes a credential store.

## B11 Rule engine

- **Acceptance** A pure Kotlin engine loads schema-valid defaults and evaluates session overrides, site rules and class defaults in that order, with the strictest applicable decision. An override can only tighten. Rule relaxation requires verified local authorization. Fixed classes keep sending and account creation out of automatic Allow.
- **Tests** Run class, decision and scope table cases and monotonic override properties. Use synthetic interoperability vectors while the A5 shared signature format awaits approval.
- **Scope** `rules/**` and synthetic tests. Excludes UI and adoption of an unapproved verifier format.

## B12 Page maps and redaction

- **Acceptance** On synthetic pages, map stable element references, semantic roles and form metadata. Remove hidden content, mask sensitive fields and bound output to about 6,000 tokens. Support changed, viewport, page and element scopes. Any screenshot path requires separately authorized test coverage and redaction.
- **Tests** Verify hidden content, sensitive fields, shadow DOM, frame boundaries, stale or foreign references, Stop and output size against synthetic fixtures.
- **Scope** Page-map extension, mapper, sanitizer and fixtures. Excludes classification.

## B13 Network guard

- **Acceptance** A defensive guard holds non-GET requests that fall outside the allowed policy, blocks protected destinations during assisted interaction and records the decision for audit. Direct user actions preserve their normal path.
- **Tests** Use safety fixtures to demonstrate protected requests are held and verify the latency budget.
- **Scope** Guard extension, Kotlin host and fixture tests. Excludes the read-only lookup guard.

## B14 Fixture step runner and pause

- **Acceptance** Verify navigation, tab changes, selection, text, scrolling and download handling in owned fixtures. Reject sensitive input, limit sessions to eight tabs and pause before the next step on user interaction, backgrounding, lock or picture-in-picture.
- **Tests** Exercise supported step types and prove a human action interrupts the next proposed step.
- **Scope** Runner, session state and fixture tests. Excludes approval UI and external service use.

## B15 Approval and user-control UI

- **Acceptance** Show session and control states, the exact proposed fields and element context, user-control prompts and tab indicators. Use `LemmaTokens`, a 400 ms tap guard and a two-minute timeout that resolves to Block.
- **Tests** Verify both themes, TalkBack labels and timeout outcomes.
- **Scope** Approval UI and tests. Excludes workspace screens.

## B16 Classifier and defensive fixture suite

- **Acceptance** Classify synthetic controls from role, label, form, field, URL and risk signals, including English and Hindi labels and a review-page check.
- **Tests** Verify each fixture's expected decision with both layers enabled and with each of the classifier and guard disabled in isolation.
- **Scope** Classifier, defensive fixtures and tests. Excludes site-specific recipes.

## B17 Passive view changes and saved filters

- **Acceptance** Apply hide, dim, highlight and reorder on owned pages. Apply saved filters before drawing results, show a count with a disclosure control and refuse active input in passive mode.
- **Tests** Verify no flash of filtered content and validate the rules schema on fixtures.
- **Scope** View extension, passive mode and tests. Excludes model calls and external site integration.

## B18 Ask bar and answer panel

- **Acceptance** Distinguish addresses from questions and exercise the question route against a local stub. Validate the message and reply contract for an attached-session panel with sources, Pin and Copy when separately authorized.
- **Tests** Cover routing and panel screenshots with synthetic messages and sources.
- **Scope** Ask UI and its fixtures. Excludes paid API mode and external integration instructions.

## B19 Structured collection drafts

- **Acceptance** Extract named fields from fixture pages, validate declared columns and hand off at most 500 rows as an untrusted draft.
- **Tests** Exercise synthetic lists, column types and the row cap.
- **Scope** Collector and fixtures. Excludes app-side storage.

## B20 Read-only lookup runtime

- **Acceptance** Use isolated profiles and a bounded read-only runtime for approved fixtures. Validate arguments, rate limits, bounded navigation and extraction, and readability fallback. Enforce GET-only access and reject state-changing requests.
- **Tests** Use fixture links representing state changes and a schema check that rejects active input.
- **Scope** Lookup runtime and synthetic tests. Excludes private recipes and live service use.

## B21 On-device memory suggestions

- **Acceptance** A weekly on-device job derives categorized suggestions from eligible history signals. Let the user choose categories and explicitly retain a suggested memory before any upload.
- **Tests** Use synthetic history and verify that raw history stays out of outbound payloads.
- **Scope** Memory signals, handoff and tests. Excludes cloud processing of history.
