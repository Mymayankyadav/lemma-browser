# BF4 · Classifier and trap suite, Watch, Collector

PR #15 continues on `task/BF4-classifier-watch-collector`, based on merged `main` at `360cf7da9afbc98eba57df1a7f1caa77c95f3735`. This CI repair is `chat-188810#70g4`, continuing head `79ce7ad9884c38ecc5557d1dbbe2090bc4a6181b`. It read the current Builder rules, all three member specs, the PR description, hand-off and complete discussion/review history before changes. The current member specs contain no Control note newer than that head, and no reviewer verdict was present. Work remains in this single PR, with member commits ordered B16, B17, then B19.

## Member evidence

| Member | Implementation and checks |
| --- | --- |
| [B16](B16.md) | Classification from redacted target/form/URL/site signals; guarded review checks before a batch and after applied steps; public native `ClassifiedGeckoDriveSeat`; 22 paired catalogue cases, 18 Kotlin host-rule replays, selected-tab audits, observation counters and an already-open WebSocket canary. New regressions cover ordinary order phrases, live unresolved links and a capped neutral full map. |
| [B17](B17.md) | Four view operations, saved filters before first paint on YouTube/Amazon/Google, hidden-items chip and closed view-only schema. Native JSON transport preserves nulls and links. Explicit manifest private exclusion and current per-origin read/view permission checks. Hydration, recycled-card and reconnect regressions accompany fourteen Chromium checks, fourteen pure Node checks, a JVM access check and native fixtures. |
| [B19](B19.md) | Typed extraction, at most 500 rows, original published-selection/native revision binding, row revalidation, audit before one untrusted draft handoff and receipt after app acknowledgment. Empty-heading, masked-root, mixed-search and pre-start recycled-content regressions accompany six column types, bounds, cancellation and native draft checks. |

## Current CI repair

PR-gate run `47769530286`, job `146462434323`, passed 21 Watch checks and failed two. The Amazon Sponsored-hydration assertion evaluated `chip()` in the page world even though the fixture defines it in the isolated world. It now uses that isolated world and retains the pending-opacity, hidden-count and post-hydration assertions. The YouTube fixture left custom result elements inline around block headings; their fragmented borders caused B12 to withhold the highlighted label. The fixture now declares block cards. A focused regression checks one border box, the visible highlight and the original item ref and label on all three result layouts. The combined reorder/hide/read assertion remains strict. Watch production scripts and B12's paint proof are unchanged by this repair.

The B16 audit reran the generated fixture server and catalogue checks and retained the exact integration boundaries below. The B19 audit identified an element-selection snapshot that could expire while two rows were captured and revalidated. Element selections now renew their already-admitted anchor through a current same-document map before comparing the complete original selection again. The native fixture exercises a two-row element-selected list; stale and recycled selections must still fail without publishing a draft.

Fresh-review repairs preserve the original same-snapshot requirement for Select before renewing refs, distinguish complete organic Amazon products from sponsored or incomplete cards, and allow a visible selected price to be collected when an unrelated heading is outside the viewport. Each has a regression that failed before its repair and passed afterward. Requested unseen title/link fields and changed selections still refuse. The three native adapter/guard integration boundaries below remain outside BF4's production scope.

## Tests run for this CI repair

- The browser-independent Node command covering CI gate/merge, B4 guard, network guard, lookup guard/profile boundaries, privacy, owned requests and Watch schema/transport passed all 124 tests after the fresh-review repairs.
- Cached Gradle 8.13, offline with strict dependency verification, passed `:rules:check :testing:compileAgentTestKotlin :testing:classifierSafetyTest :testing:watchAccessTest :testing:fixtureServerTest :testing:guardRuleTest` using Java 21 and in-process Kotlin compilation.
- `CollectorCheck` passed with explicitly synthetic item maps. The real `pageMapCollector` factory also passed an eight-snapshot JVM replay: two ordered rows survive cache rotation, while changed or missing anchors refuse without another audit or sink handoff. The same replay failed on `79ce7ad` with an expired original anchor. This is unit evidence, not a browser-capture result.
- Direct Java fixture-server checks, generated catalogue parsing and the 22 listener request replays passed, as detailed in B16. Watch's pure transport checks and JavaScript syntax checks passed, as detailed in B17.
- `git diff --check` passed. The local gate evaluated the complete 53-file BF4 diff with zero failures and zero warnings.
- Chromium-backed `watchViewTest`, `trapPagesTest`/`classifierTrapsTest` and `collectionFixtureTest`/`collectorCheck` cannot run here because the browser executable payload is absent. The normal Gradle wrapper download failed with network unreachable; the installed cache enabled the JVM tasks above. The Android assemble, unit-test and lint invocation stopped at `SDK location not found`. Device tests are not runnable here (no KVM). The new head's hosted checks are recorded in PR #15.

## Earlier build verification

- The available browser-independent Node suites passed 115 tests: CI gate/merge rules, guard listener, lookup guard/profile boundaries, privacy, owned-request contracts and the five Watch schema/transport checks.
- Offline Gradle 8.13 with strict dependency verification passed `:rules:check :testing:compileAgentTestKotlin :testing:fixtureServerTest :testing:guardRuleTest`. An installed software/dependency cache and the existing JDK compiler wrapper were used; no dependency was added or downloaded.
- The Kotlin classifier host-read exclusion/cancellation regression passed. The Collector check compiled and passed using explicitly synthetic item-map input. The new Watch transport and Collector title regressions fail against their inherited implementations and pass with the changes.
- Review-one fixes also passed `:testing:classifierSafetyTest :testing:watchAccessTest :testing:fixtureServerTest :testing:guardRuleTest`, and the expanded Collector check passed with synthetic maps.
- The Java 21 fixture-server regression passed with the generated catalogue, including active controls, service-worker content, token isolation and attempted GET/POST counters. Node parsed all 22 active documents and the worker. A JVM WebSocket client verified the idle ping/pong check and that an application frame is detected.
- `git diff --check` and the local scope gate passed during integration. Hosted scope, exact-head emulator results and the final self-review rounds are recorded in the PR body.

### Suites unavailable locally

Chromium-backed trap/page-map, Watch and collection-capture suites cannot start: the Chromium launcher has no executable payload. The wrapper initially could not download Gradle; cached Gradle later enabled the JVM tasks above. Android assemble/lint and native instrumentation still require the SDK/Gecko environment supplied by hosted CI. Device tests not runnable here (no KVM). No browser capture, emulator result or full-suite pass is inferred from compilation.

After pushing, `e2e-check` runs the hosted tests. Full-e2e at `308d386d352334085bbf01567d5a14b65e320241` passed the arm64 budget, 7/7 core and 50/51 sample cases, including B3 and all B16 fixtures. Watch's new first-paint fixture timed out. A matching Gecko Xray stylesheet failure was reproduced, the chip now uses CSSOM properties, and a fresh full run is requested. The PR's Tests run section records the final pushed head's result.

## Earlier self-review and hosted runs

The earlier build used fresh subagents to review the complete diff against `origin/main` with `REVIEW.md`. Its three rounds and subsequent emulator repairs are preserved below. The current CI repair's fresh self-review and final head are recorded separately in the PR body.

Round two fixes add safe renewal of initially admitted batch references after review reads rotate the cache, keep unknown Shorts pending, preserve visible dim/highlight effects, clear recycled effects after global snapshot invalidation, reconnect Watch on the same document, and bind Collector to the original selected snapshot. The full run on a38bc37 passed every test except Watch's new private-access assertion; the pinned Gecko source established the manifest opt-out needed for built-ins, now covered by shipping/fixture manifest and native assertions.

The third and final fresh review of 5a822bf reported six blocking findings. Root fixed the three in-scope regressions: the native trap assertion's original-step object identity, delayed Amazon Sponsored-kind filtering, and a later Collector row recycled during capture. The last two have new pure regressions; Amazon also has a Chromium frame check, and the native trap matrix retains its required Block assertion. The three original B16 outcomes below remain outside the permitted adapter/guard scope. There is no fourth self-review round. The PR body records the final local tests, full emulator result, and exact remaining Notes for Control before Ready.

Full-e2e on d95061c passed 7/7 core and 48/51 sample cases plus the arm64 budget. Runtime diagnostics traced the three failures to anchor-versus-map type metadata, an implicit fixture role omitted by B12, and Watch's outline obscuring labels under B12's paint proof. The CI repair preserves the cart Ask assertion, gives the real Collector container its admitted role, and uses a border highlight with strict subsequent-read checks. This is CI repair after the completed third review, not another self-review round. The PR body records the repaired head's full result.

The following full run on c74554a passed every BF4 case and the size budget. Its only failure was the inherited B3 transition between typing fixtures, where late IME state shrank the viewport. The scoped test repair releases editor focus during navigation and requires a stable, restored native/Gecko viewport before the next probe; it does not alter input or visibility proofs. The final head's full result is recorded in PR #15.

## Exact integration boundaries

B16's new native seat is available to the host, but the existing Gecko adapter still lacks an owned `window.open` registration hook. Pop-up tests prove refusal rather than successful session ownership. B25 separately owns signed step dispatch, so BF4 refuses passkey-required actions without a verifier. Native held HTTP requests are verified as `unattributed`; expected HTTPS Ask/Block decisions are covered by independent metadata and Kotlin rule tests. The default script-cart path still needs a trusted endpoint for held approval, and the guard-only gateway case does not produce the combined paused/Your turn UI. The B16 note names these four exact gaps and the out-of-scope adapter/guard boundaries.
