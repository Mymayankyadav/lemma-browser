# BF2 · Page maps, step runner and driving

BF2 ships B12, B14 and B15 together. The branch started on B3 and merged
`origin/main` after B3 (#6) merged. PR #11 incorporates Rework on `651e3b9`,
`8ec9425`, `3657b2d`, `7e746d8`, `62ef9fd` and `38d4aa5`. The latest
continuation hides same-color text when the backdrop is uncertain, audits
confirmed writes independently of the guard deadline, and screens link
approval addresses before displaying them.

The merge of `43d3133` retains B6's profile and tracking fixture routes beside
the BF2 drive and approval routes. The Drive and held-request device fixtures
reuse B6's running Gecko runtime through a debug-only test adapter and open
their own private sessions with the existing per-seat context ID.
The merge of `a735ffc` brings in B22. The BF2 policy adapter preserves the
passkey action class and blocks execution when it requires a passkey.
The merge of `b24d258` brings in B7's browser shell and keeps both sets of
synthetic routes and fixture checks.

| Member | Done-line evidence |
| --- | --- |
| [B12](B12.md) | Chromium covers scoped redaction, equivalent foreground and background colors, a scaled card's shadow, clipped and escaping paint, visible text in transparent frames and over a proved contrasting layer, closed disclosures, masked selects, split credentials, shadow DOM and the size budget. The frame proof covers overflowing private paint in editable regions. |
| [B14](B14.md) | The runner checks policy and the network guard around trusted Gecko input, audits outcomes and bounds the session to eight tabs. The local fixtures check live layout changes, pending frames, the tab-wide input lease and returning embedded input to the owner. The compiled Gecko fixture covers a verified same-origin frame target, retargeted release, duplicate option refs and pause on Gecko, toolbar and band input. |
| [B15](B15.md) | Native LemmaTokens chrome includes the four band states, labelled outlines, an accessible handoff, consent origins, a guarded countdown sheet and editable setup. Browser and native fixtures cover exact JSON scalar types, masked credentials, a screened link preview, original delivery before a response body completes, and independent guard checks for redirect reads. A JVM test records an Applied audit at the deadline while the check still gates further input. The theme fixtures check screenshots and TalkBack labels. |

## Verification

- All 53 local tests passed across the Chromium page-map and input fixtures, the frame registration and owned request listeners, the B4 guard spike and the gate and merge scripts.
- Strict `./gradlew test lint`, sample and browser-shell JVM tests, the merged rule-engine and fixture server checks, the browser AAR, sample APK and instrumentation APK builds passed.
- The loopback fixture server confirmed that the original 200 and 201 statuses arrive before the body completes or is interrupted. The B6 profile and tracking routes and the BF2 drive, download and approval request routes were checked in the merge continuation.
- The strict arm64 release train and APK size budget passed.

Device tests not runnable here (no KVM). The regular API 35 CI job runs the
compiled GeckoView request, input, screenshot and accessibility fixtures.

Nothing left.
