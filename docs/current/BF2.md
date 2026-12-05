# BF2 · Page maps, step runner and driving

BF2 ships B12, B14 and B15 together. The branch started on B3 and merged
`origin/main` after B3 (#6) merged. The continuation addresses both Rework
verdicts on `651e3b9` in PR #11.

| Member | Done-line evidence |
| --- | --- |
| [B12](B12.md) | The extension builds scoped, capped, redacted maps with stable references, delta reads and optional blurred captures. Chromium fixtures cover hidden labels, composed text, split credentials, shadow DOM, frames, the size budget and escaped URLs. Accessible names, live input proofs and screenshot masks use the same rendered-text checks. |
| [B14](B14.md) | The runner checks policy and the network guard around trusted Gecko input and bounds the session to eight tabs. JVM tests check pause, Stop revocation before host callbacks, batch completion, and policy and guard outcomes. The native fixture exercises every step, toolbar touch and key input, and canceling a provisional tab. |
| [B15](B15.md) | Native chrome uses LemmaTokens for the four band states, active and Your-turn outlines, tab tray status, approval and editable setup, blocked toast, and C badges. The Chromium fixture captures a real assembled submission. The JVM tests check the fields and identity of the held request, the 400 ms tap guard and the two-minute Block. The Android fixtures cover a near-bottom Gecko handoff, both theme screenshots and TalkBack labels. |

## Verification

- Chromium page-map and input fixtures and the gate and merge scripts passed all 27 tests.
- Strict `./gradlew test lint`, the fixture server check, the browser AAR, sample APK and instrumentation APK builds passed.
- The strict arm64 release train and APK size budget passed.
- Three independent continuation self-reviews found edge cases in flex text, accessible and native button labels, dynamic credential names, and observer failures during Block, expiry and batch completion. The changes include Chromium and JVM regressions for those cases.

Device tests not runnable here (no KVM). The regular API 35 CI job runs the
compiled GeckoView, screenshot and accessibility fixtures. The host supplies
the blocking guard hook used by the form lease.

Nothing left.
