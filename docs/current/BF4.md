# BF4 · Classifier and trap suite, Watch, Collector

## Current round

PR #15 continues on `task/BF4-classifier-watch-collector`, with agent `chat-188810#70g4`. This round addresses all seven findings in `codex-R-BF4-5443382-1` on `544338206d000997e0eac04edde0cb6452662c28`. The user explicitly requested the request, session, guard and mapper integrations identified by that verdict. All members remain in this PR, with repair commits ordered B16, B17, then B19.

The branch contains a normal merge of B24 from main at `9d09f43da7661edcf8a522626d61bbab47a26292`. It retains both feature suites and B24's payment handover. No rebase, force push, protected CI change or dependency change is part of this round.

## B16 · Classifier and the trap suite

Classification uses redacted role/name, form and field metadata, URL patterns, site groups, checkout/payment markers and English/Hindi action words. `ClassifiedGeckoDriveSeat` checks the page before a batch and after applied steps. Sensitive input, order/payment and review-page handoffs remain native owner actions. The paired trap catalogue covers classifier-only and guard-only execution; selected-tab audits and server counters establish the outcomes independently.

### Live script-cart approval

The default policy now captures the real same-origin script request before presenting Ask. Fetch, beacon and service-worker paths bind the held channel to the trusted click and current owned document, validate its method and body encoding, then re-run the classifier and rule policy against the captured endpoint and fields. The request stays suspended until that one approval resolves. Unknown methods, unrelated requests, lost source documents and invalid attribution cancel.

Gecko exposes a service-worker request without a tab ID. A privileged proof checks the registered WebRequest channel, its principal and private GeckoView storage context, the current owned document and actual active worker registration. That proof is permitted only in a Drive context that has had one tab. A guessed host, URL or referrer does not establish ownership.

`Bf4LiveCartFixture`, called by `testBf4LiveTrapClassificationAndReview`, exercises all three transports through the actual default classified seat. Each has a Block and Allow trial. The native sheet must show the live destination and body while the server still has zero arrivals; Block keeps zero and Allow delivers exactly one. Unit contracts cover encoding, method, ownership, click matching, worker proof, policy re-evaluation and cancellation.

### Owned popup and guard-only handoff

The sign-in popup opens as a child in the owned private tab inventory, with the opener's context, mapper, navigation constraints and tab limit. Its sensitive fields still refuse AI input. Closing it restores the opener. The guarded host owns its child session under the existing guard. Native regressions open the real popup and verify ownership, protected input refusal and the guarded request outcome.

The guard-only gateway run observes the payment denial, revokes the active Drive scope and then presents native Your turn. The same run requires zero gateway arrivals and verifies that a subsequent distinct request is canceled after pause. B24's existing owner handover remains covered by its tests.

### Native Count click

On `5443382`, API 35 reached the release hit proof but reported `Count: 0`. The touchscreen stayed down across the live Gecko/Java proof. In pinned Gecko 145, the long-tap timeout enters a long-press release path without an ordinary tap. The adapter now disables long-press recognition for the owned synthetic gesture and restores it on release, cancellation or dispatch failure. It retains the live hit proof, input fence, deadlines and post-checks.

The native Drive regression delays one hit-proof reply asynchronously by 700 ms, beyond Gecko's 500 ms long-press timer, and requires one trusted click. `Bf4ReviewFixture` retains five `APPLIED` outcomes and `Count: 5`, followed by its review-page and Collector assertions. Sources: [pinned GestureEventListener](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_145_0_2_RELEASE/gfx/layers/apz/src/GestureEventListener.cpp) and [pinned PanZoomController](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_145_0_2_RELEASE/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/PanZoomController.java). Hosted API 35 verification is recorded in the PR body.

See [B16](B16.md) for the complete trap and test inventory. No site-specific recipe or signed-passkey bypass is added; send/account/delete actions retain D23's fail-closed boundary pending B25.

## B17 · Watch

Watch supports only `hide`, `dim`, `highlight` and `reorder` against current B12 item refs. Saved filters run before first paint on YouTube, Amazon and Google, with hydration handling and the hidden-items Show control. The schema refuses click/type, there are no model calls, private tabs are excluded, and native read/view permissions are checked on every operation.

View changes acquire a tab-scoped B13 blocking lease before dispatch. Native code rechecks owner watching and rule permission after the guard acknowledges its listener. The lease covers the action and the post-action network window; restoration after pause, peer close or document change acquires a separate lease before moving connected elements. Requests from the affected tab and unassigned worker requests are canceled and audited during the lease.

`testBf4WatchGuardsLifecycleRequests` establishes an unguarded control arrival, then requires denied immediate POST and delayed GET attempts with zero arrivals during both reorder and restoration. Node tests check arm/dispatch/settle ordering, refusal, late replies, pause, close and restoration; JVM tests check native dispatch state and access rules.

Title filters normalize whitespace in both the saved phrase and page heading. The regression fails on `5443382` and passes on the repair. First-paint fixtures include indented inline headings on all three supported layouts. The earlier `watchViewTest` fixes remain: isolated-world chip assertions and block-level synthetic result cards retain strict visibility/ref checks. See [B17](B17.md).

## B19 · Collector

The audited B12 mapper publishes native list/item roles for ordinary HTML `<ul>`, `<ol>`, `<li>` and `<article>` elements. Explicit supported roles retain precedence. The same redaction, visibility and stable-reference checks apply; no separate unaudited DOM reader is introduced.

Collector extracts named fields into declared text, number, INR, boolean, URL and date columns, validates at most 500 rows, audits before the app handoff and publishes one draft marked untrusted. It binds the original selection and native document revision, renews only admitted refs as map caches rotate, rejects stale or changed items and reports a receipt after the app acknowledges its draft. The app remains responsible for storage.

Browser fixtures use ordinary list-item/article markup, hidden/redacted fields and typed values. The native classified-review fixture collects one implicit list item and one implicit article from an element-scoped selection into an audited two-row draft, preserving order, INR value and an optional null. It first proves that a stale selection fails after trusted input changes an item's heading. See [B19](B19.md).

## Verification and review

Three GPT-6.2 Sol Max builders implemented the members. A fresh author-independent subagent reviews the complete diff against main with `REVIEW.md`; the PR body records this round's findings, repairs and final test results. Earlier self-review cycles are historical and are not evidence for this new head.

Available local checks include browser-independent Node contracts, strict offline Gradle/JVM tests, fixture-server tests and asset packaging. The combined Watch/B13/request-guard check passed 66 tests during integration. Member notes contain focused regression results. The final combined commands and results are recorded in the PR body after integration.

Chromium-backed first-paint, mapper, trap and collection-capture tests cannot start locally because the Chromium executable payload is absent. Android assemble/lint and native tests require the SDK/KVM supplied by hosted CI. This restriction does not count as a test pass. Each instrumented push requests full `e2e-check`, without an `Emulator tests:` filter; the PR body identifies the exact head and run.

The Count checkpoint `c5a00ba6f11cf49c5f83cc53ae27f9f56bec5f45` requested full-e2e [47797553667](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47797553667). Its outcome and the final integration run are recorded in the PR body. The original failure is preserved in [run 47791211653](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47791211653).

## Notes for Control

The published member scopes still omit production request/session/guard/mapper paths needed by the explicit rework brief. The checkpoint scope gate rejects `agent/GeckoDriveBrowser.kt` and `agent/PageMapper.kt`; the complete integration adds the other required adapter and guard paths. The PR body lists those paths for Control. This branch does not change the scope gate or governance files to bypass that check.

The seven requested repairs are implemented and have regressions. Final self-review and hosted verification are tracked in the PR body. Earlier unresolved-integration descriptions are preserved in [the pre-rework note at 5443382](https://github.com/Mymayankyadav/lemma-browser/blob/544338206d000997e0eac04edde0cb6452662c28/docs/current/BF4.md); they are historical, not deferrals of the current brief.
