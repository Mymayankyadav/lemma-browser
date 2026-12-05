# BF2 · Page maps, step runner and driving

BF2 ships B12, B14 and B15 together. The branch started on B3 and merged
`origin/main` after B3 (#6) merged. PR #11 incorporates Rework on `651e3b9`,
`8ec9425` and `3657b2d`, including all six findings in the latest two verdicts.

The merge of `43d3133` retains B6's profile and tracking fixture routes beside
the BF2 drive and approval routes. The Drive and held-request device fixtures
reuse B6's running Gecko runtime through a debug-only test adapter and open
their own private sessions with the existing per-seat context ID.

| Member | Done-line evidence |
| --- | --- |
| [B12](B12.md) | Chromium covers scoped redaction, equivalent foreground and background colors, hidden labels, closed disclosures, masked selects, address section metadata, split credentials, shadow DOM, frames and the size budget. The frame proof covers overflowing private paint in editable regions. |
| [B14](B14.md) | The runner checks policy and the network guard around trusted Gecko input, audits outcomes and bounds the session to eight tabs. The local fixtures check live layout changes, pending frames, the tab-wide input lease and returning embedded input to the owner. The compiled Gecko fixture covers a verified same-origin frame target, retargeted release, duplicate option refs and pause on Gecko, toolbar and band input. |
| [B15](B15.md) | Native LemmaTokens chrome includes the four band states, labelled outlines, an accessible handoff, consent origins, a guarded countdown sheet and editable setup. The approval proof is bound to the target crop and can exclude disjoint generated paint and contained opacity changes. Browser and native fixtures cover exact JSON scalar types and delivery accounting when the redirect is evaluated separately. The theme fixtures check screenshots and TalkBack labels. |

## Verification

- All 48 local tests passed across the Chromium page-map and input fixtures, the frame registration and owned request listeners, the B4 guard spike and the gate and merge scripts.
- Strict `./gradlew test lint`, the fixture server check, the browser AAR, sample APK and instrumentation APK builds passed.
- A loopback check against the merged fixture server passed for the B6 profile and tracking routes and the BF2 drive, download and approval request routes.
- The strict arm64 release train and APK size budget passed.

Device tests not runnable here (no KVM). The regular API 35 CI job runs the
compiled GeckoView request, input, screenshot and accessibility fixtures.

Nothing left.
