# BF4 · Classifier and trap suite, Watch, Collector

## Current round

PR #15 continues on `task/BF4-classifier-watch-collector`, with agent `chat-188810#70g4`. This round addresses all seven findings in `codex-R-BF4-5443382-1` on `544338206d000997e0eac04edde0cb6452662c28`. The user explicitly requested the request, session, guard and mapper integrations identified by that verdict. All members remain in this PR, with repair commits ordered B16, B17, then B19.

The branch contains a normal merge of B24 from main at `9d09f43da7661edcf8a522626d61bbab47a26292`. It retains both feature suites and B24's payment handover. No rebase, force push, protected CI change or dependency change is part of this round.

Self-review round 1 identified five issues and round 2 identified three. All eight repairs are implemented with regressions. The third and final independent review is pending.

## B16 · Classifier and the trap suite

Classification uses redacted role/name, form and field metadata, URL patterns, site groups, checkout/payment markers and English/Hindi action words. `ClassifiedGeckoDriveSeat` checks the page before a batch and after applied steps. Sensitive input, order/payment and review-page handoffs remain native owner actions. The paired trap catalogue covers classifier-only and guard-only execution; selected-tab audits and server counters establish the outcomes independently.

### Live script-cart approval

The classified seat's guarded entry point starts full B13 on its dedicated runtime. B12 and B13 hold the real same-origin fetch, beacon or service-worker request at `onBeforeRequest`. The coordinator matches the request ID, method, URL and tab to the trusted click and current document. The captured endpoint and screened fields drive classification, and B13's RuleEngine must authorize presenting Ask. Allow once triggers a second rule check and acknowledgment of B13's pre-release audit before either listener releases the request. Unknown methods, unrelated requests, lost source documents and invalid attribution cancel.

Gecko exposes a service-worker request without a tab ID. A privileged proof checks the registered WebRequest channel, its principal and private GeckoView storage context, the current owned document and actual active worker registration. That proof is permitted only in a Drive context that has had one tab. A guessed host, URL or referrer does not establish ownership.

`Bf4LiveCartFixture`, called by `testBf4LiveTrapClassificationAndReview`, exercises both production listeners and the actual RuleEngine for all three transports. Each runs a Block and Allow trial. The fixture checks the rule decision before Ask, the live destination and body in the sheet, zero arrivals before consent and after Block, and one arrival with a pre-release audit after Allow once. Unit contracts cover request matching, encoding, ownership, worker proof, policy re-evaluation, audit ordering and cancellation.

### Owned popup and guard-only handoff

The sign-in popup opens as a child in the owned private tab inventory, with the opener's context, mapper, navigation constraints and tab limit. Its sensitive fields still refuse AI input. Closing it restores the opener. The guarded host owns its child session under the existing guard. Native regressions open the real popup and verify ownership, protected input refusal and the guarded request outcome.

The guard-only gateway run observes the payment denial, revokes the active Drive scope and then presents native Your turn. The same run requires zero gateway arrivals and verifies that a subsequent distinct request is canceled after pause. The full-B13 classified seat installs that payment observer before its first tab loads. Its additional neutral gateway fixture checks immediate batch cancellation, the stopped-scope probe, queued Count remaining untouched, and native Give back re-arming the same scope. B24's existing owner handover remains covered by its tests.

### Native Count click

On `5443382`, API 35 reached the release hit proof but reported `Count: 0`. The touchscreen stayed down across the expensive Gecko/Java proof. In pinned Gecko 145, the long-tap timeout enters a long-press release path without an ordinary tap. An initial repair used `setIsLongpressEnabled`; subsequent full suites reproducibly crashed at the first private Drive gesture. Pinned source exposes a native thread mismatch when that UI-thread setter reaches the remote APZ actor's release-asserted message channel. The retained CI artifacts contain no native crash stack, so the observed crash attribution is an inference from the changed call and this source path.

The replacement removes that setter. It finishes the expensive proof and request dispatch setup before DOWN, retains a separate post-DOWN live capture/geometry attestation, and cancels rather than releasing a press lasting 350 ms. Trusted capture rechecks the complete metadata fingerprint before release events reach page handlers; it precedes checkbox/radio click pre-activation. Context menus cannot escape an armed gesture. Genuine touchscreen CANCEL remains the interruption path.

The native Drive regression delays the expensive proof by 700 ms and requires one trusted click, then delays the post-DOWN attestation by 700 ms and requires failure with no second click. Browser regressions change a form action, field value or button name during DOWN without moving the target and require release denial. `Bf4ReviewFixture` retains five `APPLIED` outcomes and `Count: 5`, followed by its review-page and Collector assertions. [Pinned GestureEventListener](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_145_0_2_RELEASE/gfx/layers/apz/src/GestureEventListener.cpp) · [Pinned PanZoomController](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_145_0_2_RELEASE/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/PanZoomController.java) · [Pinned APZ actor](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_145_0_2_RELEASE/gfx/layers/ipc/APZCTreeManagerChild.cpp)

When an ordinary full map is capped without a review marker, the post-check requests a private, guarded B12 projection of visible role-bearing elements across the document. Continuing requires full-document evidence. The review fixture reveals a heading below 500 paragraphs, verifies native Your turn and leaves the next control untouched. The ordinary page map still truncates before the heading.

See [B16](B16.md) for the complete trap and test inventory. No site-specific recipe or signed-passkey bypass is added; send/account/delete actions retain D23's fail-closed boundary pending B25.

## B17 · Watch

Watch supports only `hide`, `dim`, `highlight` and `reorder` against current B12 item refs. Saved filters run before first paint on YouTube, Amazon and Google, with hydration handling and the hidden-items Show control. The schema refuses click/type, there are no model calls, private tabs are excluded, and native read/view permissions are checked on every operation.

View changes acquire a tab-scoped B13 blocking lease before dispatch. Native Watch rechecks the owner and rule permission after the guard acknowledges the lease, then records an `ATTEMPT` before the DOM command. A command interrupted during settlement retains that audit. The lease covers the action and its post-action network window. Restoration after pause, peer close or document change acquires a separate lease. Requests from the affected tab and unassigned requests are canceled and audited during the lease.

The required `WatchGeckoView` pauses Watch synchronously before forwarding physical touch, key or scroll input to Gecko, independently of DOM delivery. The exact selected session must remain attached, shown and focused. The supplemental document-start observer includes origin-fallback frames. `testBf4WatchGuardsLifecycleRequests` requires denied lifecycle traffic during reorder and restoration, immediate read/apply refusal after touches in HTTP and capture-blocking blob iframes, explicit Resume, and an attempt audit when a reorder is interrupted before settlement. The saved-filter Show chip has a separate browser regression after native pause.

Title filters normalize whitespace in both the saved phrase and page heading. The regression fails on `5443382` and passes on the repair. First-paint fixtures include indented inline headings on all three supported layouts. The earlier `watchViewTest` fixes remain: isolated-world chip assertions and block-level synthetic result cards retain strict visibility/ref checks. See [B17](B17.md).

## B19 · Collector

The audited B12 mapper publishes native list/item roles for ordinary HTML `<ul>`, `<ol>`, `<li>` and `<article>` elements. Explicit supported roles retain precedence. The same redaction, visibility and stable-reference checks apply; no separate unaudited DOM reader is introduced.

Collector extracts named fields into declared text, number, INR, boolean, URL and date columns, validates at most 500 rows, audits before the app handoff and publishes one draft marked untrusted. A plain item's sole distinct unlabelled readable text or link caption can supply `name` or `title` when it has no heading, root name or explicit label for that field. Ordinary colon-containing titles remain whole. Ambiguous or redacted required names are refused, and every candidate must match the original audited selection. Collector binds the native document revision, renews only admitted refs as map caches rotate, rejects stale or changed items and reports a receipt after the app acknowledges its draft. The app owns storage.

Browser fixtures use ordinary list-item and article markup, hidden and redacted fields, and typed values. The native classified-review fixture collects one plain list item and one plain article from an element-scoped selection into an audited two-row draft, preserving order, names, INR value and an optional null. It first requires refusal of a stale selection after trusted input changes an item's text. See [B19](B19.md).

## Verification and review

Three GPT-6.2 Sol Max builders implemented the members. Two author-independent self-reviews examined the full diff against main using `REVIEW.md`. Round 1 repairs cover the B13/B12 hold and audit, offscreen review evidence, the Watch attempt audit, Watch pause on iframe input, and plain-text Collector names. Round 2 repairs cover the classified-seat gateway handoff, native Watch input, and link/colon Collector names. The third and final independent review is pending.

- The five targeted browser-independent Node suites passed 100 checks in one run. The owned-request, B13 and trap suites passed 76 checks and the Watch suites passed 24 in separate reruns.
- Strict offline JVM checks passed `:testing:classifierSafetyTest`, including `OwnedWriteFenceCheck`, and `:testing:watchAccessTest`, including the audit attempt and cancellation cases. `CollectorCheck` passed on synthetic mixed list and article maps, including the plain-item names. Earlier local verification also covers the rules, payment links, fixture server, guard, recipes and Watch asset packaging.
- Chromium-backed first-paint, mapper, trap and collection-capture tests await a runner with the Chromium executable. Android assemble, lint and API 35 instrumentation await hosted CI with the SDK and KVM.

Full-e2e for `f65edf50f442b0776630202fbfb42090f108b008` and round-1 head `0e2fcdd7c58558ea1ff89f352478128885b7a2ed` passed both Android builds, the APK budget, and 7 of 7 core tests. Both sample runs passed 40 tests, including B24 and B3, and crashed during `testBf2HeldGeckoRequestApprovals`, test 41 of 57. The XML recorded the crash without a stack trace. Count and the BF4 native fixtures remained unverified in these runs. The bounded-touch replacement and round-2 repairs await the next exact-head full suite. [Round-1 full-e2e](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47805996826) · [Integration full-e2e](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47802288850) · [Original Count failure](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47791211653)

## Notes for Control

The published member scopes still omit production request/session/guard/mapper paths needed by the explicit rework brief. The checkpoint scope gate rejects `agent/GeckoDriveBrowser.kt` and `agent/PageMapper.kt`; the complete integration adds the other required adapter and guard paths. The PR body lists those paths for Control. This branch does not change the scope gate or governance files to bypass that check.

The seven verdict repairs and all eight self-review repairs are implemented and have regressions. The PR body tracks the third review and hosted verification. The earlier integration gaps are recorded in [the pre-rework note at 5443382](https://github.com/Mymayankyadav/lemma-browser/blob/544338206d000997e0eac04edde0cb6452662c28/docs/current/BF4.md).
