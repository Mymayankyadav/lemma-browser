# BF2 · Page maps, step runner and driving

## Current continuation

Agent: `chat-858885#6hb8`. This continuation addresses `R-BF2-78d13e5-1`
and Control's 6 December 2026 06:15 UTC note. The remaining work is to
prevent AI edits when a field becomes sensitive during `beforeinput`,
exclude unreachable fixed text from map entries and derived names, and
verify related paths across the complete B12, B14 and B15 bundle.
The verification below records the previous head until this continuation
finishes its regression tests and fresh-subagent self-review.

PR #11 delivers B12, B14 and B15 on top of the merged B3, B6, B7 and B22 work. It keeps the existing profile and tracking routes, browser shell fixtures and passkey classifications. The latest continuation addresses both Rework verdicts on `799f7df`.

| Member | Implementation and verification |
| --- | --- |
| [B12 · Page maps and redaction](B12.md) | The map exposes stable references, roles, names, states, autocomplete, input type and form actions for viewport, page, element and delta reads. Chromium and Firefox fixtures check hidden glyphs, referenced names and visible contrasting cases. The tests cover ordinary borders and outlines, sibling surfaces, partial clipping, shadow DOM, transparent frames and masked editors. The 2,000-button fixture checks the serialized budget. Pixel checks verify privacy covers before returning a blurred screenshot. |
| [B14 · Step runner, tabs and pause](B14.md) | The runner drives navigation, history, reload, tabs and the trusted element steps. JVM fixtures check the eight-tab limit and pause before the next step on owner input and lifecycle changes. A trusted tap identifies the actual editor. The one-use edit rechecks the node, frame, focus, selection, value and sensitivity at dispatch. Firefox tests cover editable text, search and textarea, a site veto, reclassification and focus moving inside a trusted event. Same-origin iframe and open shadow fixtures exercise scope-local focus changes. The API 35 fixture requires the replacement editor to receive zero characters and zero input events. |
| [B15 · Driving, approval and Your turn](B15.md) | Two theme fixtures render the four driving states, setup, consent, handoff and tab badges and inspect their TalkBack labels. The native sheet shows the verified element crop and assembled fields. JVM tests exercise the 400 ms tap guard and two-minute Block timeout. Card patterns and known credentials in GET, POST and JSON names and values are masked and prevent release. The guard receives exact destinations. Separate assertions cover screened origins in audit and tab displays and confirmed writes that are still awaiting their guard post-check at the deadline. |

## Verification

- All 64 Node tests passed across the Chromium fixtures, held requests, guard behavior, and gate and merge rules. The compositor regression also delayed real visibility reports to verify that a stale frame cannot disclose a caption.
- Strict Gradle tests, lint, the rule engine and fixture-server checks, the browser AAR, and both sample APK builds passed. The sample ran 38 debug JVM tests and 37 release JVM tests. The tab-read regression uses the debug runtime fixture. The browser shell passed ten JVM tests per variant.
- The signed Firefox 145.0.2 build passed 17 trusted-editor scenarios across ordinary, framed and open shadow editors and the map fixtures. Pixel comparisons covered the sibling, border, outline, border image and gradient. The fixed handoff was readable and eligible at seven viewport sizes and on the separate 320 × 160 fixture.
- The built Java server returned the expected drive, frame, untitled, approval and download fixtures. It reported the original 200 and 201 write statuses before their delayed or interrupted bodies completed.
- The arm64 release train passed. The APK measured 216,968,890 bytes against a budget of 238,261,788 bytes.
- The repository scope gate passed all 52 changed paths.

Device tests not runnable here (no KVM). The API 35 instrumentation APK includes the native driving, held-request, screenshot and TalkBack fixtures. The repository's `full-e2e` job runs them after the required reviews.

Firefox may omit a visible caption beside unbounded paint. A page can also reclassify the original field after it receives a permitted `beforeinput` and stop event propagation. On Firefox 145 the page can then receive a native edit on that same field. The runner reports failure, even if the page restores its classification, and the replacement stays empty.

Nothing left in the bundle implementation.
