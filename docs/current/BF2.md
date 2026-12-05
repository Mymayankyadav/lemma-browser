# BF2 · Page maps, step runner and driving

BF2 ships B12, B14 and B15 together. The branch started on B3 and merged
`origin/main` after B3 (#6) merged.

| Member | Done-line evidence |
| --- | --- |
| [B12](B12.md) | The extension builds scoped, capped, redacted maps with stable references, delta reads and optional blurred captures. Chromium fixtures cover hidden text and controls, credentials, shadow DOM, frames, the size budget and URL escaping. |
| [B14](B14.md) | The runner checks policy and the network guard around trusted Gecko input, audits results, and bounds the session to eight tabs. JVM tests check pause, Stop, policy and guard outcomes. The Native fixture exercises every step, history restoration, downloads and owner touch. |
| [B15](B15.md) | Native chrome uses LemmaTokens for the four band states, approval and setup sheets, Your-turn prompt and highlight, blocked toast, and tab badges. JVM tests check the 400 ms guard and two-minute Block. The Android fixture contains both theme screenshot and TalkBack checks. |

## Verification

- Chromium page-map and input fixtures and the gate and merge scripts passed all 25 tests.
- Strict `./gradlew test lint`, the fixture server check, the browser AAR, sample APK and instrumentation APK builds passed.
- The strict arm64 release train and APK size budget passed.
- Three independent self-review rounds found issues in page-map redaction, native input and navigation, and approval proofs. The changes include regression evidence for those findings.

Device tests not runnable here (no KVM). The regular API 35 CI job runs the
compiled GeckoView, screenshot and accessibility fixtures.

Nothing left in the implementation.
