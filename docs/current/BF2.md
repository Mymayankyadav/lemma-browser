# BF2 · Page maps, step runner and driving

BF2 ships B12, B14 and B15 together. The branch started on B3 and merged
`origin/main` after B3 (#6) merged. PR #11 includes the fixes from both rounds
of Rework on `651e3b9` and `8ec9425`.

| Member | Done-line evidence |
| --- | --- |
| [B12](B12.md) | Chromium covers scoped redaction, hidden labels and closed disclosures, masked selects, address section metadata, split credentials, shadow DOM, frames and the size budget. The capture proof checks painted masks in the retrieved frame and rejects unbounded ink. |
| [B14](B14.md) | The runner checks policy and the network guard around trusted Gecko input, audits outcomes and bounds the session to eight tabs. The native fixture exercises every step, matching duplicate option refs to Gecko choices and pausing on owner input in Gecko, the toolbar and the driving band. |
| [B15](B15.md) | Native LemmaTokens chrome includes the four band states, labelled input and read outlines, a viewport-preserving handoff, consent origins, a guarded countdown sheet and editable setup. The owned Gecko fixture checks actual request fields and server behavior for Allow once, Block and expiry. The theme fixtures check screenshots and TalkBack labels. |

## Verification

- Chromium page-map and input fixtures, the owned request listener, the B4 guard spike and the gate and merge scripts passed all 40 tests.
- Strict `./gradlew test lint`, the fixture server check, the browser AAR, sample APK and instrumentation APK builds passed.
- The strict arm64 release train and APK size budget passed.
- Three self-review rounds verified the frame masks, request encoding and ownership, and cancellation before state observers. Regression tests cover a background request before the trusted click and ordering within the click's millisecond.

Device tests not runnable here (no KVM). The regular API 35 CI job runs the
compiled GeckoView request, input, screenshot and accessibility fixtures.

Nothing left.
