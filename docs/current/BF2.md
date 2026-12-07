# BF2 · Page maps, step runner and driving

Task: BF2 · Agent: chat-683147#v8qk (6 December CI repair)

## API 35 follow-up after `eb5d9ce`

Both targets passed their visibility checks. The held click obtained a painted
crop, then the document withdrew the proof. A fresh capture can now bind a
new witness to the original held target before any click. For a second Type on
the same focused editor, the driver can reprove focus without tapping the native
caret. The Firefox fixture checks both directions of focus transfer and the
Chromium fixture checks that a withdrawn witness cannot authorize a held crop.
[Focused instrumentation report](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47704771181/job/146256731892)

The next API 35 run passed the complete held-request fixture. The focus transfer
also produced the required refusal and zero input events. Gecko then requested
the software keyboard during the next step. Keyboard requests now follow
ownership of the page throughout the drive.
[Instrumentation report on 65dc233](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47706246471/job/146261394417)

## API 35 follow-up after `00a3b19`

The emulator reached the native Stop check in the held-request fixture and the
“Frame clicks 1” lookup in the driving fixture. Both theme cases passed.
[Instrumentation report](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47697122776/job/146232571160)

The approval sheet now keeps its header and Stop button mounted when the
verified preview arrives. The page map checks the backdrop of every line of
wrapped text, including the corresponding area in a transparent frame.
The driving fixture lays out its two editor reports separately and leaves room
for the frame above the fixed handoff control on a phone. Its trusted event
handlers and exact map and outcome assertions still run.

## CI repair after `32a88cc`

The failing emulator run found “Send approved fixture” in the page map and
reached the first click. Both that click and the Drive viewport read need a
redacted capture. Even an otherwise empty capture sends a witness rectangle.
GeckoView 145's native dispatcher rejects arrays of arrays, so it could not
deliver the rectangles or the held request's field tuples to Android. Both
extension ports now send JSON text. Android decodes it before checking the
document, witness pixels, field types and request identity.
[CI run](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47689701803/job/146209198856)
· [GeckoView array conversion](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_145_0_2_RELEASE/widget/android/jni/GeckoBundleUtils.cpp#L189-L203).

On the Drive fixture, Gecko also generates option-group captions with
`::before`. Capture temporarily suppresses these labels and verifies the
resulting paint. Firefox 145.0.2 mapped and prepared both named click targets
with the original glyph checks.

The CI report traced both theme crashes to a null accessibility description on
a layout container. The fixture now looks up exact labels through unlabeled
ancestors, attaches the tab badge before inspecting its node and keeps the
normal and compact layouts inside the activity window so Stop is visible to
accessibility.

This continues PR #11 on `task/BF2-page-maps-step-runner-driving`. The bundle
contains B12, B14 and B15 in that order. Earlier rounds implemented Control's
6 December 2026 09:35 UTC direction, closed the B14 document-lifecycle gap
and fixed the blocking findings from fresh self-review.

## Status

All three members are implemented. The final round follows Control's
6 December 2026 15:21 UTC note: `origin/main` (BF1, BF3) is merged with both
sides' fixture-server fixtures kept, one fresh whole-diff self-review ran, its
five fail-open findings are fixed with regressions, and every other finding is
recorded under "Known gaps (Harden)". Nothing left for Ready.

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

The third fresh review extends the final privacy checks to guarded page reads,
tab labels and held-request release. A read must still match its private snapshot
credential seal after the guard post-check; a changed or unavailable seal blocks
the entire map and screenshot with no cached audit origin. The exact held request
is screened again immediately before release using the original clicked document
and accumulated credential knowledge. The map also verifies the embedding
composition of child frames. Screenshot traversal retains the painted shell of
skipped content and rejects unbounded border-image paint; crop preparation removes
that border paint before proving its covers.

Round 4 adds bounded independent checks for top-layer and highlight paint,
rejects unproved generated border-image fills and outlines, and screens grouped
representations of known numeric credentials through every shared consumer.
Held approval captions and cached crops now share fresh privacy evidence with
the actual fields. The delayed Android read fixture uses the public step kind
across its module boundary. The original editor value/selection assertions and
ordinary map, crop and request controls remain in the regression suite.

Round 5 keeps an immediate terminal Stop in the approval modal, visible while
the preview scrolls and available to touch, keyboard and TalkBack. Pixel proof
now handles all computed background-image kinds and canvas propagation. SVG
glyph visibility uses its actual fill. Generic card screening handles Unicode
digits and grouping without a discovered credential, in both shared browser
consumers and the native fallback.

Round 6 canonicalizes the values of localized decimal glyphs for known numeric
credentials. Screenshots refuse unbounded outer-SVG overflow and prove crop
clipping. Check and Select observe the exact trusted change inside shadow
roots. Ordinary approval captions receive fresh publication and rendering
checks. Terminal cancellation preserves the bound receipt channel and delays
only the outcome/audit until an already confirmed write can be accounted for,
while input and redirect authority are revoked immediately.

Round 7 closes permanently clipped ordinary-text and SVG-cover visibility gaps,
unions overlapping exact credentials before replacement, and requires live
proof for list-marker paint in full captures and crops. Palette changes rebuild
an approval through a distinct bounded check; the native result publishes the
held caption, fields and verified bitmap together. Superseded or expired checks
cannot restore cached content or cancel a newer current offer. Pending sheets
retain immediate Stop, and detached decisions cannot reach the runner.

Round 8 closes the first-held publication gap and preserves the owner's four
setup choices through palette rebuilds. Maps account for overlapping foreground
glyphs and CSS replacement images. Capture refuses unproved backdrop filters and
text transformations, while crops may suppress and reprove them. The shared
privacy helper removes every Unicode variation selector and withholds IDNA
hostnames whose Unicode display form it cannot prove safe.

Round 9 fixes card masking beside numeric metadata, ordinary text beyond a
reachable scroll start, and private silhouettes generated through CSS masks.
Known credentials are retained within the same document after their controls
are cleared or removed, while separate live-set seals still invalidate old
read/capture proofs. A new credential also invalidates a witnessed held crop.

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
| Pause on touch U5, key, keyboard, leaving, locking and picture-in-picture | `DriveGeckoView`, owner chrome dispatch and `StepRunner` revoke the active batch. `ownerTouchPausesBeforeTheNextStepAndIsAudited` checks U5. JVM cases cover every listed pause reason; API 35 directly exercises touch, key and Stop. |
| Session state and up to eight tabs | `StepRunnerTest` covers the typed state machine, guard ordering and terminal Stop; `rejectsNinthTabAndRequiresNativeOwnerResumeAfterStop` checks the eight-tab limit. API 35 checks ordinary tab ownership, open/switch/close and interrupted-open recovery. |

The sensitive-input handoff waits for the network post-check, uses a generic
label and screened origin, and audits before publishing the result.
[Member evidence and pinned Gecko contracts](B14.md).

### B15 · Driving band, approval sheet and Your turn

| Done | Code and verification |
| --- | --- |
| Driving, waiting, Your turn and you are driving; C badges and blocked toast | `DriveChrome`, `GeckoDriveSeat` and both theme fixtures check the four states, controls, C badges, announcement and toast expiry. The modal keeps terminal Stop visible and accessible; the actual held-request case verifies Stop before the tap guard denies the write and queued step. |
| Approval sheet with element crop and exact fields | `testBf2HeldGeckoRequestApprovals` checks a visible real crop, assembled form fields and distinct JSON scalar types. Listener and JVM fixtures check exact release, masking, consent and audit provenance. |
| 400 ms tap guard and two-minute Block timeout | JVM and theme fixtures check 399/400 ms and both buttons. The held-request fixture checks that Block/expiry leave the request unsent and record Block. |
| Your-turn prompt and highlight | Both themes check the prompt and return controls; the native fixture checks the target outline near the bottom of a Gecko viewport. A full-page target retains a usable card. |
| LemmaTokens, mockups 03–06, both themes and TalkBack | `DriveChrome` and `DriveSetup` use `LemmaTokens` colors and typography. Rendered-view fixtures assert token-color pixels, text presence and accessibility labels/actions; they do not assert font metrics or run the TalkBack service. The editable setup task, presets, durations, approval ring, masked fields, crop and badge labels are covered. |

The existing receipt/post-check tests retain delivered POST and approved GET
outcomes across delayed bodies, redirects and pending or denied post-checks.
Workspace screens remain outside scope. [Member evidence](B15.md).

## Tests run

### 6 December, 19:47 UTC CI repair

| Check | Result |
| --- | --- |
| API 35 `:sample:connectedDebugAndroidTest` | Device tests not runnable here (no KVM). The four instrumented cases await CI. The failed head's archived XML identifies the first held click, the null screenshot and both accessibility stack traces. |
| Exact Warm Paper and Warm Graphite screenshot and TalkBack fixture bodies | Both passed in an isolated API 35 Robolectric activity with native graphics, including the compact Stop, palette pixels, tab badge, spoken labels and actions. |
| Native port decoder and pixel witness | An API 35 Robolectric check round-tripped the JSON text through GeckoBundle and the production decoder. The mask rejected a bitmap with one incorrect covered pixel. The held-field type and masking flag survived the round trip. |
| Firefox 145.0.2 on the two CI fixture pages | The full capture painted the password and grouped select in the witness color, preserved the public green swatch and restored the original pixels. The approval crop passed its witness check. A trusted click held the original POST until Allow and delivered the exact typed JSON fields through the test port. |
| Gradle 8.13 with strict verification | `:testing:check`, debug library, sample and instrumentation assembly, `:sample:testDebugUnitTest` (62 tests) and both debug lint tasks passed. |
| `node --test --test-concurrency=1 tests/pagemap/*.test.mjs tests/drive/*.test.mjs` | Chromium 156 passed 102 of 107 on both the starting head and the repair. The same five failures are recorded under Known gaps. |
| `python3 tests/drive/gecko-editor.test.py` | Firefox passed 19 of 20, including the new select-label capture regression. The known-credential case selects the “Plain editor” text entry and reports the same three errors on both heads. |
| Gate, merge, B4 guard, network guard and lookup Node suites | 77 passed. |
| Arm64 release and APK budget | Passed. The APK measured 217,237,069 bytes against a budget of 238,261,788 bytes. |

### Earlier final review round

Final round (head after the 15:21 UTC corrections; Chromium is the Playwright
build `/opt/pw-browsers/chromium-1243`, Chrome for Testing 158.0.8127.88,
passed as `CHROME_BIN`):

- `node --test --test-concurrency=1 tests/pagemap/*.test.mjs tests/drive/*.test.mjs`: 106 tests, 101 pass, 5 fail. The same five fail identically on the pre-round head `5a47d52` (the merge does not touch these files) and are listed under Known gaps: they are fixture premises or stricter-than-needed refusals in this Chromium build, none a leak.
- The four new regressions (below) fail on the pre-round code and pass after the fixes.
- `node --test --test-concurrency=1 scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs testing/guard/*.test.mjs testing/lookup/*.test.mjs`: 77 passed.
- `./gradlew :testing:fixtureServerTest`: passed after the merge (both sides' fixtures). `./gradlew :testing:check --continue`: `fixtureServerTest`, `lookupGuardTest`, `networkGuardTest` and `guardLoopbackFixtureTest` ran; `:rules:compileKotlin` cannot resolve `kotlin-build-tools-impl:2.2.21` here, so the Kotlin parts did not run.
- `python3 -m py_compile tests/drive/gecko-editor.test.py`: passes (Firefox and geckodriver are absent, so the suite itself cannot run).
- Not runnable here: Gradle JVM unit tests, lint and assembles for `:sample`/`:browser-core` (no Android SDK, Kotlin build-tools dependency unresolved), the Firefox editor suite, API 35 instrumentation, both-theme screenshots and TalkBack checks (no KVM), and the arm64 APK budget. `pr-gate` and `full-e2e` run them on this head.

Earlier rounds' local checks:

- `node --test --test-concurrency=1 tests/drive/owned-request.test.mjs tests/drive/privacy.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs`: 62 passed after the round-9 corrections.
- `node --test --test-name-pattern='a tab input lease' tests/drive/page-input.test.mjs`: 1 passed.
- `java ../control/RunFixtureHost.java`: the Java 21 source launcher compiled five source classes and ran `FixtureServerTest` plus `NavigationPolicyCheck` with the same two fixture resource roots as `testing/build.gradle`. Both host checks passed; the B4 check covers 10 fixture routes, 11 denied URLs and six tab-origin cases. This is a direct Java run, not a Gradle result.
- Round-9 focused checks: all 26 owned-request listener tests and all 11 privacy helper tests pass. The new PAN/metadata helper case failed on the reviewed head before its fix.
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
| Strict Gradle JVM tests, lint, AAR/APK builds and Android test compilation | No Gradle distribution/cache, full JDK toolchain or Android SDK is installed. The wrapper would require unavailable downloads on the nearly full disk. `pr-gate` builds, compiles the instrumentation, runs JVM/fixture checks and lint. The fixture-server main was also run directly as recorded above. |
| API 35 trusted input, both theme screenshots and TalkBack label/action checks | Device tests not runnable here (no KVM). The existing `full-e2e` fixture runner includes these tests; accessibility coverage uses Android node/action APIs. |
| Arm64 release and APK budget | Android build dependencies are unavailable; the existing `full-e2e` APK-size job owns this check. |

Control and the current BUILDER protocol explicitly allow these environment
limitations to be recorded and Ready posted after the fresh self-review. The
repository workflows are unchanged. The standalone Firefox and Chromium suites
remain explicit local commands; they are not claimed to be present in `pr-gate`.

## Self-review

The 19:47 UTC CI repair received one fresh independent review under H1–H4.
It reported zero blocking findings.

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

Round 3: another fresh GPT-6.2 Sol Max reviewer and two independent read-only
helpers reviewed all 58 files at `b207b633e2e901a726d315c4316e2b39e99d6a4a`.
It found five H3 findings. All five are fixed with regressions:

| Finding | Correction and regression |
| --- | --- |
| Guarded read and tab-list source becomes private during the post-check | Private snapshot credential seal, fresh exact-document validation after the guard, rejected stale maps/screenshots and null blocked-read audit. `GeckoEditorTest.test_read_publication_requires_the_same_credential_set_and_live_document` covers changed values and preserved-root replacement. `testBf2TrustedStepsAndOwnerPause` adds delayed stable/changed map and tab cases, including bitmap recycling and a newly private echo with a still-public host. |
| Held fields become known credentials while the sheet waits | Retained exact request/document hold, a bounded final screen at Allow and immediate fail-closed network decision. Three new listener tests cover late credentials, source proof ordering and missing/mismatched/expired/canceled screens. `held preview, palette redisplay and release reject reclassified captions, crop pixels and fields` covers silent value/classification changes, document replacement and the ordinary receipt. `releaseSourceVisibilityControlsAuditAndRememberedConsent` checks native audit and consent. |
| Invisible iframe text enters maps and names | Verify the embedding frame's composition as well as local glyph contrast. `framed captions require visible embedding paint throughout a nested frame chain` checks both scopes and referenced names, filters/occlusion, actual pixels and visible-frame controls. |
| Skipped-content box paints outside screenshot masks | Retain the element's outer painted box while skipping its unpainted contents. `screenshots mask a private skipped element's painted shell without traversing its contents` checks the exported private-shell pixels and skipped generated content. |
| Outset border image escapes screenshot and crop covers | Treat outset border ink as unbounded, and remove it before crop proof. `border image outsets cannot carry private pixels into a screenshot or approval crop` checks actual pixels, restored styles and refusal when an author override prevents sanitization. |

Round 4: a new fresh GPT-6.2 Sol Max reviewer reviewed the whole diff at
`b1bcf217173eea5264d41ed92a77d34c8beeed17`, with an independent B12 helper.
An additional native helper was blocked by an automated safety check and returned
no review; the lead completed the native and cross-member static review itself.
This round found six blockers. All six are corrected with regressions:

| Finding | Correction and regression |
| --- | --- |
| H4: Android fixture references an internal class in another module | Use public `StepKind.READ_MAP` in the four delayed map/tab regression cases. The instrumentation compilation gate checks the module boundary; local Android compilation remains unavailable. |
| H3: held sheet republishes a newly private target caption and crop | `held previews require a crop proof and release requires the same proof` and `onlyTheBoundCropCanOpenAHeldApprovalAndTheCaptionIsNotRepublishedOnAllow` check listener/native binding. `held preview, palette redisplay and release reject reclassified captions, crop pixels and fields` checks real browser requests; API 35 adds a no-sheet/no-write late-caption case with ordinary receipt controls. |
| H3: top-layer paint escapes ancestor-pruned map and capture walks | Independent bounded checks through hidden ancestry, author shadow trees and frame documents. `private top-layer paint through pruned ancestors refuses screenshots and crops` and `a top-layer cover prevents covered captions and derived names from being published` inspect pixels, maps/names, pending removal and capture invalidation. |
| H3: selection shadow escapes screenshot covers | `selected text and custom highlights cannot carry private paint into an approval crop` checks actual private ink, refusal and recovered ordinary capture. Safe selected native-editor maps remain available for the unchanged nested-editor report; captures refuse their unproved selection paint. |
| H3: grouped representation of a known OTP/PIN escapes screening | Four executable tests in `tests/drive/privacy.test.mjs` cover spaces, Unicode dashes, numeric compatibility glyphs, overlaps, decoded URLs and ordinary controls. `known grouped codes are masked in maps, capture, typing and form previews` covers both map scopes, names, screenshot masks, autocomplete metadata, Type and form fields; the held-field fixture also covers a grouped value. |
| H3: generated canvas proof ignores border-image fill | `generated border-image fills and outlines cannot substitute the canvas contrast proof` verifies actual glyph visibility, both map scopes and the referenced name, with ordinary generated contrast restored as a control. |

Round 5: another fresh GPT-6.2 Sol Max reviewer and two fresh read-only helpers
reviewed all 59 files at `8245c0c2ffb6ff08621b88140e4aa43588edfb3c`. It found
four H3 blockers. All four are corrected with regressions:

| Finding | Correction and regression |
| --- | --- |
| Approval modal hides terminal Stop | A fixed modal header keeps immediate visible and accessible Stop. Both themes check its accessibility action and fixed position while scrolling. The actual held-request fixture presses Stop before the tap guard and verifies no write or queued step. `stopDuringTheTapGuardDeniesTheHeldRequestAndDiscardsTheQueuedStep` verifies lease cancellation, Block audit and terminal mode. |
| Screenshot coverage misses private CSS background paint | Treat every computed background image kind as image paint and independently check root/body canvas sources. `an image propagated to the canvas cannot escape screenshot or approval crop masks` checks full refusal, sanitized crop pixels and restoration. `GeckoEditorTest.test_element_background_copy_is_masked_in_full_and_cropped_pixels` checks actual Gecko element-copy pixels and ordinary crop success. |
| HTML color incorrectly proves SVG glyph visibility | Prove actual opaque solid fill without competing stroke; omit unproved paint. `SVG text and referenced names require visible glyph fill` compares pixels, both map scopes and names, preserving a visible SVG and ordinary HTML control. |
| Generic card screen misses common Unicode forms | Shared and native generic PAN checks normalize decimal code points and common grouping, including mixed space/dash runs, while preserving the 13–19-digit policy. Two executable helper tests, the browser map/form/Type case, `genericUnicodeCardTextHandsOffBeforeTheApprovalAndKeepsOrdinaryLengths` and `signedAllowMasksUnicodeCardFieldsWithoutAnUpstreamCredentialHint` cover empty discovered-secret sets and ordinary length controls. |

Round 6: a new fresh GPT-6.2 Sol Max lead and two fresh read-only helpers
reviewed the complete 59-file diff at
`baf44640ad32ae882089202c1a5547e125fb6ae2`. Both helpers completed their
reports. An automated safety check rejected the lead's final response with
"possible cybersecurity risk" after its coverage checkpoint had reported the
complete blocking list. This is not counted as a clean final review. All five
reported blockers are corrected with regressions:

| Finding | Correction and regression |
| --- | --- |
| H3: localized decimal representation of a known OTP bypasses masking | Canonicalize ordinary decimal values while preserving source spans. `known codes match decimal values across scripts and mask the original display span`, decoded-URL coverage and the real grouped-code consumer fixture check localized codes, exact passwords and public numeric controls. |
| H3: terminal Stop, pause or deadline discards a confirmed write receipt awaiting its native callback | Retain the exact receipt channel across authority revocation. Four `retirement…` listener tests and `anInterruptedBatchWaitsForTheExactReceiptAndKeepsQueuedInputRevoked` cover exact receipts, all three termination paths and unsent controls. The API 35 held-request fixture confirms a real 201 before Stop while native callbacks are delayed, then checks Applied, terminal mode, queued-step denial and failed-post-check cleanup. |
| H3: an ordinary Allow republishes a newly private cached target caption | Clear cached presentation, screen after the guard, and require fresh matching names for rendered outlines. `nonHeldApprovalOnlyPublishesTheCaptionAfterTheGuardAndLiveScreening`, `aFailedFreshScreenDoesNotPublishAnOrdinaryApproval`, both theme fixtures and `an approval caption needs a live privacy proof even when its bounds stay fixed` check each boundary and ordinary controls. |
| H3: overflow-visible SVG paint escapes an outer SVG cover | Check outer SVG clipping before crop intersection; temporarily apply and prove clipping for crops. `private SVG descendants outside the viewport are excluded from full capture and crops` checks actual overflow pixels, full refusal, ordinary clipped output, restoration and author-override refusal. |
| H4: shadow-root checkbox/select effects are reported as failed | Observe trusted non-composed changes at the exact verified root/node. `GeckoEditorTest.test_shadow_check_and_select_record_trusted_noncomposed_change` checks synthetic refusal and trusted effects. API 35 checks Applied Check/Select audits and the exact `Shadow changes 1/1 · checked · Green` report. |

Round 7: another fresh GPT-6.2 Sol Max lead and two new independent helpers
reviewed the 59-file diff at `4cc23aa1a79b4a8ab397a45757f84a5fad685b6a`.
Both helpers completed their reports. An automated safety check again rejected
the lead's final response with "possible cybersecurity risk" after its concrete
checkpoints. This is not a clean final review. All five reported H3 findings
are corrected with regressions:

| Finding | Correction and regression |
| --- | --- |
| Ordinary text exports a permanently root-clipped suffix | Require full ordinary-text reachability along an unscrollable root axis while retaining Control's fixed-box intersection case. `ordinary text partially clipped by the root stays out of maps and referenced names` checks actual pixels, both scopes, names and scroll-enabled recovery. |
| Opaque SVG graphics can hide a supposedly visible caption | Include SVG descendant fill/stroke, marker and instanced paint in the backdrop proof. `SVG text and referenced names require visible glyph fill` adds front rectangle, path and stroked-line covers, actual pixels and restored text/name controls. |
| Normal custom counter markers escape screenshot proof | Temporarily suppress list markers and verify the computed result for full captures and crops. `list marker paint needs a live capture proof even with normal content` covers named counters, decimal ordinals, supported `symbols()`, generated list items, author overrides and restored ordinary output. |
| Exact-only overlapping credentials leave private fragments | Union all original exact spans before replacing them. `overlapping exact credentials are fully masked in either discovery order` and `overlapping exact credentials are masked in map titles and attribute names` cover both discovery orders, real consumers and public controls. |
| Palette changes redisplay a stale held-approval presentation | Distinct bounded checks bind each rebuild to the exact held request and crop; the native result includes the verified bitmap before caption/fields mount. Two listener cases, the live held-preview/release browser case, `heldApprovalRedisplayPreservesTheOriginalOfferOnlyWithFreshProof`, `supersededApprovalProofsCannotReopenOrCancelTheCurrentOffer` and `aPositiveApprovalProofAtItsDeadlineCannotRestoreTheOffer` cover changed data, supersession and deadlines. Both themes check pending Stop, detached buttons and withheld content; API 35 retains the same valid request across both palettes and confirms its write. |

Round 8: a new fresh GPT-6.2 Sol Max lead and two fresh read-only helpers
reviewed the entire 59-file diff at `57eb851c074b328159c23065156da499ceb85990`.
They completed the verdict and reported seven blockers: one H2 and six H3.
The full available host checks passed on that pin. No additional B14 blocker
was established. All seven findings are corrected with regressions:

| Finding | Correction and regression |
| --- | --- |
| H3: first held approval mounts content before its newer live proof | The first held sheet now waits for the same typed caption/fields/crop proof as redisplay. Both theme fixtures defer first publication, prove the cached address/fields exist but remain hidden, test a Block without release and retain an unchanged positive request. The real held-request fixture waits for its verified first body before consent. |
| H2: palette change loses the owner's setup draft | The current setup snapshots task, preset, duration and History search before removing its views. Both themes edit all four, change palette and assert the exact Start selection; a new request restores its own defaults. Detached Start callbacks are ignored. |
| H3: backdrop filters can composite private pixels beyond element covers | Full capture refuses live backdrop filters; crops remove them and verify the resulting cascade. `backdrop filters cannot reproduce private pixels outside their screenshot covers` compares source-dependent pixels, ordinary full output, sanitized crop, restored paint and author-override refusal. |
| H3: foreground HTML glyph and replacement paint is absent from visibility proof | The bounded inventory records raw HTML glyph ranges and replaced paint, excluding the exact candidate text. `foreground HTML glyphs and CSS replacement images can occlude map captions` checks actual covered/uncovered pixels, both scopes, referenced names and ordinary controls. |
| H3: IDNA hostname publication omits the Unicode credential representation | Withhold display proof for `xn--` labels without changing the authority URI. `unproved internationalized hostnames are withheld in each URL representation` and `IDNA hostnames stay out of displayed URLs and approval addresses` check Unicode/ASCII/percent representations, a locally fulfilled synthetic main origin, map and approval consumers and ordinary ASCII controls. |
| H3: variation selectors survive cleanup and interrupt credential matching | Normalize the full Unicode `Variation_Selector` property. `variation selectors disappear from public text and cannot split a known credential` and `variation selectors cannot expose codes or passwords in maps, typing and form previews` check public text, names, known credentials, proposed typing and fields. |
| H3: CSS text transformation can paint a credential absent from source text | Full capture refuses unproved transformed glyphs; crops remove the transformation and reprove the plan. `transformed DOM text and native captions cannot paint a known credential in captures` checks split DOM text, native captions, public controls, actual original/restored pixels and author-override refusal. |

Round 9: a new fresh GPT-6.2 Sol Max lead and independent read-only helpers
reviewed all 59 files at `1cf9ea9d65d7bc3327319a461b943bc997ec718c`. An automated
safety check interrupted the B14 helper after its host checks; the lead
completed its native coverage and returned a complete whole-diff verdict.
It reported four H3 blockers and no additional H1, H2 or H4 finding. All four
are corrected with regressions:

| Finding | Correction and regression |
| --- | --- |
| A PAN followed by numeric metadata is omitted or only partly masked | Union overlapping complete candidates at contiguous digit-run boundaries in the shared helper and native fallback. `card screening covers overlapping candidates beside numeric metadata`, the actual bridge/listener field test and the browser card pixel/map/Type/form case retain the 20-contiguous-digit public control. Existing native generic-card and signed-Allow fixtures cover the same values. |
| Ordinary text can partly lie before the reachable scroll origin | Require the full text range within the root's directional scroll extent. The existing root-clipping browser fixture now checks default LTR negative-scroll clamping, unchanged unseen-prefix pixels, changed visible-tail pixels, both scopes and referenced names, while retaining positive scroll and fixed cases. |
| CSS masks reproduce private glyphs outside screenshot covers | Full and crop proof refuse standard/prefixed image masks and mask-border/generated sources. `CSS mask and clip sources cannot reproduce private silhouettes in full or cropped captures` compares separate SVG source and destination pixels, refusal, unchanged source paint and successful ordinary captures after source removal. |
| A read republishes a known value after its credential editor disappears | Keep bounded same-document history separate from the live-change revision. `known credentials remain private after removal, clearing and reclassification in one document` checks full/delta/name/capture/Type/origin/held consumers, live-seal withdrawal and new-document reset. `credential history overflow keeps the same document unavailable after the controls are gone` checks sticky failure. The legacy origin case now retains same-document privacy and the new document supplies the public control. |

Related integration checks before round 10 extended the same paint-source
proof to referenced clipping paths and SVG URL filters. Referenced clips can
imprint a separate glyph silhouette and are refused without changing the
author's clipping. The expanded mask/clip fixture retains ordinary inline
inset/circle controls. URL filters can import private pixels through `feImage`;
full capture refuses them, while a crop may suppress and reprove the filter.
`SVG filter images cannot reproduce private pixels in full or cropped captures`
checks destination pixels, suppression and restoration, author-override
refusal and an ordinary `brightness()` control. These two related integration
extensions are separate from round 9's four fresh-review findings.

Round 10 (pre-merge head `5a47d52`) reported five findings that the previous
chat did not get to fix.

Final round (Control, 15:21 UTC, one review): a fresh subagent that wrote none
of the code reviewed the whole diff of the merge head `40d392d` against
`origin/main` under the fail-open bar, with Chromium probes. It confirmed all
five round-10 items as fail-open and found no other fail-open path; all five
are fixed, each with a regression in `tests/pagemap/page-map.test.mjs`:

| Finding (fail-open) | Correction and regression |
| --- | --- |
| A card number or known code split into spaced flex items (`gap`) reaches the map as separate unmasked groups | `paintedLineMasks` also checks each visual row regardless of gaps and masks the smallest spans whose joined text redacts; a fragment that redacts alone is judged both masked and left out, so it neither implicates its neighbours nor separates a split value. Rows over 64 fragments or 8,192 characters are masked whole. `spaced flex groups of a card number or known code are masked across the gap` (4×4 card groups, 3+3 and per-digit OTP, a known password between the halves, and a visible `Qty 2 / Price 15` control). |
| The visible label of a sensitive `<select>`'s chosen option is not credential history, so it appears unmasked in other text and other selects | `secretValues` yields the selected option's label and text as well as its value. `the visible labels of a sensitive select are credential history`. |
| A native button caption counts when only part of its face is reachable | The caption's content box must lie wholly in the reachable range (`visiblePageRect(..., true)`). Covered by the scroll-edge test below (root off-left button, placed control). |
| Text partly beyond a nested scroller's reachable edge (negative overflow) is published whole | `documentFootprint` applies the full-text reachability rule to each nested scroll container in its own content coordinates. `text and native captions beyond a reachable scroll edge stay out of the map` (offset paragraph, nested and root captions; below-the-fold text inside a scroller stays in the page map). |
| Glyph ink is assumed to match the layout box: a font with empty or displaced outlines publishes text nobody sees | `inkHidden` draws every distinct glyph of the text (and native captions) in its computed face on a canvas of the text's own document and requires ink, all inside the glyph's advance box (11 px tolerance at 32 px). Faces the canvas cannot resolve, and non-default `font-feature-settings`/`font-variation-settings`, count as unproven. `text drawn with empty or displaced glyphs stays out of the map` (blank font, outlines moved 20,000 units left, a native caption; a real web font and ordinary text stay). |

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

Round 5 recorded another nonblocking Harden case: loss of the native commit
reply port can report generic `FAILED` instead of the explicit sensitivity
result. The native edit still has its guard and no unguarded fallback. This
exceptional transport-outcome classification remains for Harden.

Round 6 recorded a conservative padded-frame refusal: maps include iframe
padding in their coordinate projection, but hit testing subtracts the border
alone. A valid target in a padded same-origin frame may therefore be refused.
The existing padded-frame map fixture and unpadded native frame fixture cover
the two paths separately; this remains for Harden. The evidence table above now
distinguishes JVM lifecycle-reason coverage from directly exercised API 35
touch, key and Stop cases.

Round 7 added two nonblocking notes: ordinary search fields expose a filled
state while omitting the displayed value shown in the plan's example; hardware
Tab from an underlying Gecko/toolbar focus can pause and close the approval
before focus moves into the modal. The existing map/type and both-theme
accessibility-action fixtures cover their respective ordinary controls. These
conservative edge cases remain for Harden.

Round 8 also records conservative IDN display withholding: the extension has
no existing trusted Unicode-hostname decoder, so addresses with an IDNA label
cannot obtain display proof. Raw navigation destinations remain private and
unchanged; held writes requiring destination proof are refused. The public
ASCII controls in the URL helper and real consumer fixtures remain available.

Final round (Control 15:21 UTC) non-blocking findings and environment results,
each with its reproduction:

- Over-masking of short secrets: `pagePrivacy.clean` masks every occurrence
  of a short known value page-wide. Repro: a sensitive `<select>` whose
  selected value is `a`; every `a` in the page text becomes `••••`.
  Stricter than needed.
- Static native buttons in Chromium: `<input type=button value="Ordinary">`
  in normal flow can get an empty name in Chromium while a positioned one is
  named (Gecko's visible-face path is expected to accept it; unverified here).
  Stricter than needed.
- Per-digit CVC or code boxes with no known value and no sensitivity marker
  (`<span>1</span><span>2</span><span>3</span>`) are ordinary digits to the
  map; recognising them is classification (B16).
- The glyph-ink proof refuses text it cannot reproduce: non-default
  `font-feature-settings`/`font-variation-settings`, and glyphs whose ink
  overhangs their advance by more than about a third of an em (some swash
  italics, isolated combining marks). Repro: `<p style="font-feature-settings:'tnum'">Total</p>`
  is left out of the map. Stricter than needed.
- The row check can mask visible neighbours whose joined text happens to form
  a Luhn-valid number or a known value. Repro: two adjacent flex cells
  `4111 1111` and `1111 1111`. Stricter than needed.
- Chromium 158 (Chrome for Testing 158.0.8127.88) results for existing
  fixtures, identical on `5a47d52` and on the final head:
  `backdrop filters cannot reproduce private pixels outside their screenshot covers`
  (the fixture's premise that a `backdrop-filter` changes the disjoint sample
  does not hold in headless `--disable-gpu`), `a top-layer cover prevents covered
  captions and derived names from being published` (after the 20 s overlay
  transition is removed the caption is still covered, so the final
  "caption painted" premise fails), `selected text and custom highlights cannot
  carry private paint into an approval crop` (`::selection`/`::highlight`
  `text-shadow` does not paint in this build, so the premise fails), `a screenshot
  proof retires when the painted document changes` (the ordinary crop proof is
  refused, `null`, after the generated-ink step: fail-closed), and `same-color
  text stays out of viewport and page entries and referenced labels` (the hidden
  headings stay out; the `Content-box fallback` button on `/incomplete-backdrop`
  gets an empty name: stricter than needed). None publishes hidden or private
  content. Repro: `CHROME_BIN=<chromium 158> node --test --test-name-pattern='<name>' tests/pagemap/page-map.test.mjs`.
