# BF2 · Page maps, step runner and driving

Task: BF2 · Agent: chat-731482#q9mv

This continues PR #11 on `task/BF2-page-maps-step-runner-driving`. The bundle
contains B12, B14 and B15 in that order; there is no member PR. This continuation
implements Control's 6 December 2026 09:35 UTC direction, closes the B14
document-lifecycle gap and fixes the blocking findings from fresh self-review.

## Status

All three members are implemented. The continuation is undergoing independent
fresh-subagent self-review before Ready. Browser and Android execution is
unavailable in this workspace and is accounted for explicitly below.

## What changed in this continuation

Fresh self-review also found a B12 hidden-text leak through CSS motion-path
rotation. The shared backdrop proof now treats `offset-path` as uncertain paint,
including positioned surfaces, ancestor paths and generated canvas backdrops.
A regression checks actual rendered pixels for an element and `body::before`,
omits the hidden caption and its `aria-labelledby` name from viewport and page
maps, and requires ordinary visible contrast to return when the motion path is
removed. The existing layered-heading positive fixtures remain unchanged.

`GeckoDriveBrowser` now requires a fresh native nonce echo, the exact editor
ticket and an unchanged page-map connection epoch before sending a typing
payload. The isolated guard proves its capture listener on the original
document and exact route element. The proof is consumed once and expires after
1,500 ms; a stale, absent or malformed proof yields a sensitivity refusal.

The final editing check is installed on Gecko's browser-owned chrome event
target in the system group. It survives document listener replacement and runs
after page `beforeinput` and legacy `textInput` handlers. Missing capture,
changed document ownership, changed focus or changed sensitivity cancels the
native transaction before mutation. The constrained actor is part of the
already built-in page-map extension, with no new dependency or page-callable
privileged interface. The earlier fail-closed guards remain installed.

The original Firefox input and passive-textarea regression retains its exact
value, backward selection and zero page-input assertions. A separate regression
starts with a valid nonce, replaces the document before dispatch while retaining
the same root and editor, and requires zero trusted edit events. The API 35
fixture exercises both in-flight replacement cases through the actual native
runner. JVM tests cover nonce/ticket/epoch validation and single-use consumption.
Ordinary Gecko input, textarea, frame and shadow editing stays covered by the
real platform fixture; Chromium asserts refusal when its platform guard is absent.

The second fresh review's six privacy findings are also fixed. Backdrop proof
rejects invisible canvas pseudos and preserves the outer paint of skipped
content. Screenshot proof covers formatting-pseudo ink and sanitizes target
crops. Credential discovery includes every selected sensitive option. Type
screens the exact proposed text before approval and at the final edit boundary.
Audits rescreen the prepared source after the asynchronous guard post-check.
Signed-allowed script submissions retain their exact endpoint and owned request
hold. Each has a regression described in the member notes and review table below.

## Every member's Done and evidence

### B12 · Page maps and redaction

| Done | Code and verification |
| --- | --- |
| Refs, roles, names, states, autocomplete, type and form actions | `PageMapper` and `page-map.js` expose screened structured elements. `tests/pagemap/page-map.test.mjs` asserts the fields, form method/action and stable references. |
| Remove hidden and zero-width text; mask sensitive fields | Privacy and paint/reachability checks apply to entries and derived names. Fixtures cover password/card/OTP fields, sensitive selects, split credentials, hidden and same-color text, fixed offscreen text, clipped captions and private origins. |
| Shadow DOM and iframes | Fixtures retain visible open-shadow, slotted and same-origin-frame content and suppress opaque or unproved content. |
| Approximately 6,000 tokens | The 2,000-button fixture checks a full serialized map close to 6,000 estimated tokens and caps its delta at the same budget. |
| Viewport, page, element and sinceLast | Scope/delta fixtures check stable refs, replacements, removals, stale targets and incompatible baselines. |
| Optional blurred screenshot | The capture proof and `ScreenshotMask` verify painted masks before export. Chromium fixtures check actual masked pixels and overflow; the native fixture checks retained public and removed private swatches. |

B12 classification work remains outside scope. [Member evidence](B12.md).

### B14 · Step runner, tabs and pause

| Done | Code and verification |
| --- | --- |
| Navigate, back, forward, reload, open/switch/close tabs | `GeckoDriveBrowser` dispatches owned Gecko operations. `testBf2TrustedStepsAndOwnerPause` checks navigation/history, selected tab ownership and interrupted-open recovery. |
| Trusted click, type, select, check, scroll and download | The native fixture checks each step's actual effect, trusted event counts, duplicate-labelled choices, both scroll directions and downloaded bytes. Firefox verifies ordinary text/search/textarea/frame/shadow edits and site veto. |
| Refuse sensitive input | Native and isolated one-use proofs plus the browser-owned final guard enforce the exact editor boundary. `NativeEditorProofTest`, the original `GeckoEditorTest.test_reenabled_editor_after_nested_reopens_receives_no_native_input`, the new pre-dispatch reset case and the API 35 reset cases check refusal, unchanged values/selections and zero page input events. Earlier OTP, password, focus, form and lifecycle cases remain. |
| Pause on touch U5, key, keyboard, leaving, locking and picture-in-picture | `DriveGeckoView`, owner chrome dispatch and `StepRunner` revoke the active batch. `ownerTouchPausesBeforeTheNextStepAndIsAudited` checks U5; JVM and API 35 fixtures cover the remaining owner and lifecycle signals. |
| Session state and up to eight tabs | The typed state machine, guard ordering, terminal Stop and eight-tab limit are covered by `StepRunnerTest` and the native fixture. |

The sensitive-input handoff waits for the network post-check, uses a generic
label and screened origin, and audits before publishing the result.
[Member evidence and pinned Gecko contracts](B14.md).

### B15 · Driving band, approval sheet and Your turn

| Done | Code and verification |
| --- | --- |
| Driving, waiting, Your turn and you are driving; C badges and blocked toast | `DriveChrome`, `GeckoDriveSeat` and both theme fixtures check the four states, controls, C badges, announcement and toast expiry. |
| Approval sheet with element crop and exact fields | `testBf2HeldGeckoRequestApprovals` checks a visible real crop, assembled form fields and distinct JSON scalar types. Listener and JVM fixtures check exact release, masking, consent and audit provenance. |
| 400 ms tap guard and two-minute Block timeout | JVM and theme fixtures check 399/400 ms and both buttons. The held-request fixture checks that Block/expiry leave the request unsent and record Block. |
| Your-turn prompt and highlight | Both themes check the prompt and return controls; the native fixture checks the target outline near the bottom of a Gecko viewport. A full-page target retains a usable card. |
| LemmaTokens, mockups 03–06, both themes and TalkBack | Native rendered-view screenshot fixtures inspect token colors, type and accessibility nodes. The editable setup task, presets, durations, approval ring, masked fields, crop and badge labels are covered. |

The existing receipt/post-check tests retain delivered POST and approved GET
outcomes across delayed bodies, redirects and pending or denied post-checks.
Workspace screens remain outside scope. [Member evidence](B15.md).

## Tests run

Local baseline and implementation checks:

- `node --test --test-concurrency=1 tests/drive/owned-request.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs`: 40 passed.
- `node --test --test-name-pattern='a tab input lease' tests/drive/page-input.test.mjs`: 1 passed.
- JavaScript syntax checks on extension and fixture scripts, Python syntax, and inline HTML-fixture script syntax passed during implementation.
- Local scope-gate evaluation passes with no failures or warnings. `git diff --check` passes. No protected path or dependency change.

These checks will be rerun after the fresh review and their final results
recorded here. No previous continuation's browser or Gradle pass is attributed
to this head.

Suites unavailable in this workspace:

| Suite | Reason and existing gate |
| --- | --- |
| Full Chromium map and input suites | The installed launch wrapper points at a missing Chromium executable; the focused launch exits before assertions. No browser download is attempted on the nearly full disk. |
| Firefox 145.0.2 editor suite, including the named hand-off regression | Firefox and geckodriver are absent. The harness preserves the original assertions and packages the actual actor and schema; no local pass is claimed. The same in-flight document-lifecycle cases are also in the native API 35 fixture. |
| Strict Gradle JVM tests, lint, fixture-server checks, AAR/APK builds and Android test compilation | No Gradle distribution/cache, full JDK toolchain or Android SDK is installed. The wrapper would require unavailable downloads on the nearly full disk. `pr-gate` builds, compiles the instrumentation, runs JVM/fixture checks and lint. |
| API 35 trusted input, both theme screenshots and TalkBack | Device tests not runnable here (no KVM). The existing `full-e2e` fixture runner includes these tests. |
| Arm64 release and APK budget | Android build dependencies are unavailable; the existing `full-e2e` APK-size job owns this check. |

Control and the current BUILDER protocol explicitly allow these environment
limitations to be recorded and Ready posted after the fresh self-review. The
repository workflows are unchanged. The standalone Firefox and Chromium suites
remain explicit local commands; they are not claimed to be present in `pr-gate`.

## Self-review

Round 1: a fresh GPT-6.2 Sol Max reviewer, who wrote none of the code, reviewed
all 58 changed files at `ed0f1c97f89ced4e243dd0b3c609a6b23f511e9b` against
`origin/main`, every member spec, the latest Control notes, REVIEW.md and mockups
03–06. It reported one H3: motion-path rotation was absent from B12's fail-closed
backdrop predicate. The builder fixed it with the element and generated-canvas
regressions described above. The two evidence notes were clarified: no earlier
Gradle pass is attributed to this head, and API 35 covers replacement during the
callback while the separate pre-dispatch case is covered in Firefox.

Round 2: a new fresh GPT-6.2 Sol Max reviewer and independent read-only helpers
reviewed the full diff at `4b8cf38362b15ed14c9ba39daf903e9b0af97e1b`. The builder
team fixed all six H3 findings with regressions:

| Finding | Correction and regression |
| --- | --- |
| Invisible generated contrast and omitted outer paint | Visible-only canvas proof; skipped-content outer paint remains uncertain. `nonpainting and skipped-content backdrops cannot expose hidden captions` compares rendered pixels and names in both scopes. |
| Private formatting-pseudo shadow outside screenshot covers | Ancestor `::first-line` / `::first-letter` ink checks plus crop sanitization. `formatting pseudo shadows cannot carry credentials beyond screenshot covers` checks the actual shadow pixels before, during and after capture. |
| Missing secondary selected credential | Bounded enumeration of every selected value. `every selected credential value is masked in map echoes and refused in held fields` exercises maps, form preparation, bridge and denied release. |
| Source becomes private during asynchronous post-check | Fresh source screening before audit, with no cached fallback. JVM delayed-screen/error/deadline/Stop tests and a deterministic API 35 silent-value-update case. |
| Known credential previewed or typed into an ordinary editor | Early proposed-text screening, exact text binding and final native re-screening. Three Firefox regression groups and an API 35 Ask-policy case with an ordinary approved-text control. |
| Signed Allow bypasses script-request binding | `AllowRequest` retains its exact endpoint and uses the owned hold. Three real signed-rule JVM regressions cover exact endpoint, credential refusal, receipt audit and missing-endpoint rejection. |

A third fresh reviewer will review the complete corrected diff before Ready.

## Known gaps (Harden)

Conservative omission of unproved text or crops, and suppression of source
attribution or session consent after proof withdrawal, remain the previously
recorded nonblocking Harden cases under Control's rule. They do not waive the
sensitive-input requirement.

Round 2 also recorded two nonblocking Harden cases: Gecko's URL-encoded
`formData` groups repeated values by name and loses their interleaving with
other names; a form control named `form` can cause a native property-getter
failure, which the bridge turns into a refused map. Neither permits a leak or
write, and neither is changed in this continuation.

Nothing left in the bundle's implementation. Fresh-review completion and final
local test accounting are required before posting Ready on this branch.
