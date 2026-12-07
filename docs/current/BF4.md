# BF4 · Classifier and trap suite, Watch, Collector

PR #15 continues on `task/BF4-classifier-watch-collector`, based on merged `main` at `360cf7da9afbc98eba57df1a7f1caa77c95f3735`. This continuation is `chat-798143#h3h6`. It read the current Builder rules, all three member specs, the PR description, hand-off and complete discussion/review history before changes. No newer BF4/B16 Control note or reviewer verdict was present. Work remains in this single PR, with member commits ordered B16, B17, then B19.

## Member evidence

| Member | Implementation and checks |
| --- | --- |
| [B16](B16.md) | Classification from redacted target/form/URL/site signals; guarded review checks before a batch and after applied steps; public native `ClassifiedGeckoDriveSeat`; 22 paired catalogue cases, 18 Kotlin host-rule replays, native classifier-only and guard-only passes, selected-tab audits, observation counters and an already-open WebSocket canary. Host reads cannot overlap review. |
| [B17](B17.md) | Four view operations, saved filters before first paint on YouTube/Amazon/Google, the hidden-items chip and closed view-only schema. Native JSON transport preserves nulls and links; peer-close restores chat changes. Eight Chromium checks, two pure Node checks, a native bundle check and a new native first-paint/commands fixture. |
| [B19](B19.md) | Typed extraction from current B12 item refs, at most 500 rows, audit before one untrusted draft handoff and a receipt after app acknowledgment. Empty-heading and masked-root regressions accompany the six column types, validation, bounds and cancellation checks. |

## Tests run in this continuation

- The available browser-independent Node suites passed 112 tests: CI gate/merge rules, guard listener, lookup guard/profile boundaries, privacy, owned-request contracts and the two Watch schema/transport checks.
- Offline Gradle 8.13 with strict dependency verification passed `:rules:check :testing:compileAgentTestKotlin :testing:fixtureServerTest :testing:guardRuleTest`. An installed software/dependency cache and the existing JDK compiler wrapper were used; no dependency was added or downloaded.
- The Kotlin classifier host-read exclusion/cancellation regression passed. The Collector check compiled and passed using explicitly synthetic item-map input. The new Watch transport and Collector title regressions fail against their inherited implementations and pass with the changes.
- The Java 21 fixture-server regression passed with the generated catalogue, including active controls, service-worker content, token isolation and attempted GET/POST counters. Node parsed all 22 active documents and the worker. A JVM WebSocket client verified the idle ping/pong check and that an application frame is detected.
- `git diff --check` and the local scope gate passed during integration. Hosted scope, exact-head emulator results and the final self-review rounds are recorded in the PR body.

### Suites unavailable locally

Chromium-backed trap/page-map, Watch and collection-capture suites cannot start: the Chromium launcher has no executable payload. The wrapper initially could not download Gradle; cached Gradle later enabled the JVM tasks above. Android assemble/lint and native instrumentation still require the SDK/Gecko environment supplied by hosted CI. Device tests not runnable here (no KVM). No browser capture, emulator result or full-suite pass is inferred from compilation.

After pushing, `e2e-check` runs the hosted tests. A selected diagnostic run was used for the inherited B3 viewport refusal; the complete suite must run without an `Emulator tests:` line before Ready. The PR's Tests run section records the result and any environmental limitation for the final pushed head.

## Self-review

Fresh subagents review the complete diff against `origin/main` using the current `REVIEW.md`. The final round count, blocking findings fixed with regressions and any exact findings still open after the prescribed maximum of three rounds are recorded in the PR body.

## Exact integration boundaries

B16's new native seat is available to the host, but the existing Gecko adapter still lacks an owned `window.open` registration hook and a safe non-web classifier marker. Its native tests prove refusal at those boundaries; they do not claim successful pop-up ownership or live external class metadata. Those adapter paths are outside BF4's published scope. B25 separately owns signed step dispatch; BF4 continues to refuse passkey-required actions without a verifier. The B16 note names these gaps precisely. Native held HTTP requests are verified as `unattributed`; expected HTTPS Ask/Block decisions are covered by the independent paired metadata and Kotlin rule tests.
