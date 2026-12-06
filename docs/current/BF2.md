# BF2 · Page maps, step runner and driving

Agent: `chat-858885#6hb8`. This continuation keeps PR #11 and branch
`task/BF2-page-maps-step-runner-driving`. It addresses Rework
`R-BF2-78d13e5-1` on `78d13e58e6400aa35fc889573c69e64c2d8ba8ae` and
Control's 6 December 2026 06:15 UTC note.

## Status: not Ready

B12 and B15 have no remaining implementation finding from the independent
full-PR self-review. B14 fixes the reported stopped-`beforeinput` OTP case,
but a broader Firefox regression still violates the same sensitive-input
requirement. The bundle is incomplete. No Ready is appropriate while this
regression fails.

| Member | Implementation and evidence |
| --- | --- |
| [B12 · Page maps and redaction](B12.md) | Viewport, page, element and delta reads expose references, roles, names, states, autocomplete, input type and form actions within the serialized budget. Entries and names now share a reachability proof for fixed boxes, document scroll extent, nested scrollers, frames and shadow slots. Native captions must fit their painted face. A customizable select withholds unproved option labels and stale option references. Map, privacy, capture and ordinary below-fold controls pass in the Chromium suite. |
| [B14 · Step runner, tabs and pause](B14.md) | Navigation, history, reload, eight-tab ownership, click, type, select, check, scroll, download and owner/lifecycle pause remain implemented. The edit path checks Gecko's native `textInput` after `beforeinput`, rolls back at early `input` capture, and sends live sensitivity refusals through the guard post-check to a sanitized Your turn. The original zero-change/zero-input OTP case passes. The document-reset case below remains blocking. The compiled Android fixture covers native steps, owner pause, both editors and newly private audit origins. |
| [B15 · Driving, approval and Your turn](B15.md) | The four native states, target highlight, crop and exact-field sheet, 400 ms tap guard, two-minute Block timeout, blocked toast, C badges and LemmaTokens controls remain covered by JVM and API 35 fixtures. Held-request approval and audit now require both final source screening and a current native proof. Failed/canceled input, detachment, navigation and download paths revoke stale origins. A confirmed approved native GET submission keeps its delivery receipt, including across delayed bodies and pending/denied post-checks, while ordinary navigation is not enrolled as an approved submission. |

## Remaining B14 blocker

`GeckoEditorTest.test_reenabled_editor_after_nested_reopens_receives_no_native_input`
uses the shipped extension on stock Firefox 145.0.2. During a native legacy
edit event, the fixture replaces the document twice from nested event
handling, removes the temporary read-only state, and reclassifies the same
editor as `autocomplete="one-time-code"`. Both an input and a passive
textarea listener reproduce the failure.

The operation returns a sensitivity refusal, but Gecko still changes
`Original` to `OSyntheticginal`, collapses the backward selection, and sends
one page `input` event. The required result remains `Original`, selection
`[1, 3, "backward"]`, an empty replacement and zero input events on either
editor. The regression preserves those assertions and is intentionally red.

The current capture and temporary read-only fallback does not provide an
editing boundary independent of page-controlled document replacement.
A replacement boundary must be implemented and tested before Ready; reporting
the refusal after the page has observed the edit is insufficient. No privileged
browser hook is claimed or shipped in this continuation.

## Verification on this continuation

- The complete Node command below passed **74/74**, including the Chromium
  map/input fixtures, held-request transport, B4 guard and gate/merge rules.
- Stock Firefox 145.0.2 ran **12 test groups**: **11 passed**, and the named
  document-reset regression failed for **both controls**. Passing groups
  include the original stopped-`beforeinput` OTP case, a legacy event,
  backward selection and undo history, ordinary text/search/textarea,
  same-origin frame and open-shadow typing, site veto, focus transfer,
  missing capture, removed/reinserted guards and failed-effect origin screening.
- Strict Gradle `test lint :testing:check :testing:jar
  :browser-core:assembleDebug :sample:compileDebugAndroidTestKotlin
  :sample:compileDebugAndroidTestJavaWithJavac` passed. Sample JVM tests:
  **42 debug and 41 release**. Browser-shell JVM tests: **10 per variant**.
  Rule-engine checks, the fixture-server check, lint, the browser AAR and
  Android instrumentation compilation passed.
- Debug and instrumentation APK packaging is being checked separately; no
  current release APK budget result is claimed here yet.
- `git diff --check` passes. No dependency or protected-path change was made.

```sh
node --test --test-concurrency=1 \
  tests/pagemap/page-map.test.mjs tests/drive/page-input.test.mjs \
  tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs \
  scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs

FIREFOX_BIN=/path/to/firefox-145.0.2 \
GECKODRIVER_BIN=/path/to/geckodriver \
python3 tests/drive/gecko-editor.test.py

FIREFOX_BIN=/path/to/firefox-145.0.2 \
GECKODRIVER_BIN=/path/to/geckodriver \
python3 tests/drive/gecko-editor.test.py \
  GeckoEditorTest.test_reenabled_editor_after_nested_reopens_receives_no_native_input
```

Device tests not runnable here (no KVM). The API 35 fixture remains the CI
evidence for actual Android input, theme screenshots and TalkBack behavior.
That environment exception does not excuse the reproduced B14 failure.

Self-review: two independent full-diff passes in this continuation, by
`bf2_fresh_review` and `bf2_final_review`. The final reviewer wrote no code,
reviewed the complete `origin/main` diff against all member specs, Control's
notes and mockups 03–06, and held BF2 for the B14 failure above. It reported
no other blocking finding. Related hidden-label, stale-origin, held-source,
GET-receipt and editor-lifecycle defects were fixed with regression coverage.

Conservative behavior for Harden: unproved text/crops can be omitted, and a
detached source proof can suppress session consent and source attribution
while a screened Allow once remains available. These are not used to waive
the remaining sensitive-edit misfire.

Exact gap: B14's sensitive-input Done criterion remains unmet for the named
document-reset regression. Resolve it, rerun the affected suites and fresh
self-review, and obtain the API 35 CI results before treating BF2 as complete.
