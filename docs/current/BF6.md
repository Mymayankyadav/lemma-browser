# BF6 Companion landing

B34 adds the Companion's Live and Hand-off modes. B35 connects drawing attachments and read-only marks to the Companion. The landing branch merges B34 at `3425e0a` and B35 at `33d695e`, in order, from main at `84d1985`.

## Merge resolutions

- `FixtureTest.java` retains the B38 research tests and all B35 drawing, capture and mark entry points.
- `MainActivity.kt` retains the tab-group import and the shell resource alias used by B35.
- `testing/build.gradle` registers both the B40 screenshot checks and B35 drawing checks and includes both sets of Android sources.

## Fixture integration

- Restored main’s provider screenshot and both browser intent assertions in `testB18AskProvidersScreenshot`. It starts the production provider flow with the Companion transport absent. The adjacent `testB18AddressQuestionsOpenCompanion` exercises the transport-backed route.
- `testB18AnswerArrivingInFullscreenAppearsAfterExit` establishes that Gecko exposes the fullscreen control before opening Ask. It still sends the question, enters fullscreen, delivers the reply and checks the answer after exit.
- `testB28HistoryAndSystemBack` waits for the title and loading completion on both pages and checks the catalogue entry before selecting native home. It then exercises both forward steps.
- `testB30GeckoContextMenusAndOwnerActions` explicitly starts its unregistered Ask scenario without the sample host’s default callback. It then installs the callback and checks dispatch.
- The B40 screenshot readiness check now obtains the browser through the fixture’s existing shell lookup. This supports both the direct view and B34’s Companion wrapper, including in `testFullscreenRotationWithThePersonalBrowser`.

## Companion fixes

- Firefox reports a native alt-text fallback on a loaded image. The page map now distinguishes that unused fallback from generated content that can paint. The B34 fixture on desktop Gecko changed from a refused plan to a plan with password, OTP, PIN, card and payment masks. The host S-1/S-4 test also verifies that author-generated captions still refuse capture. The device pixel assertions in `testB34GeckoJpegRedaction` check the encoded result.
- The B34 and B35 fixtures tap the visible row in its own popup window. `testB34LateHandOffPinsToTheOriginalPage` exercises New topic, and `testB34PickingDrawingAndAnotherTabStayLocal` exercises the context and tab menus. The B35 Live route opens the omnibox before navigating after rotation in `testB35DrawnCaptureRedactsBeforeEncoding`.
- The ephemeral HTTPS certificates now have distinct serial numbers. Previously each fresh key shared an issuer and AndroidKeyStore’s default serial of 1. In a temporary NSS database the second certificate failed with `SEC_ERROR_REUSED_ISSUER_AND_SERIAL`; assigning a different serial succeeded. The existing pinned handshake and exact-certificate check still run for each fixture. `testB34OnlyHttpsPageChipsReachTheFakeRelay` and `testB35DrawnCaptureRedactsBeforeEncoding` exercise that setup.
- `testB34PickingDrawingAndAnotherTabStayLocal` now taps the rendered heading inside the picker. HTTPS navigation failures report the requested fixture path, whether the selected address and title matched, and the TLS server stages. The drawing fixture reports the same stages at its existing deadline.
- `testB35MarksReanchorAndClear` mounts its Gecko session in the empty fixture window and submits the first annotation after content paint and agreement between Gecko’s viewport and the native marks layer. It still checks the applied reply, painted box, scroll, re-anchoring and clear.
- The private-entry, guest catalogue and Personal tracking fixtures start with a fresh Personal tab store before checking the catalogue. The SecureFill device tests mount their own Gecko view in the empty, focused fixture window. These changes address the initial run’s catalogue and editor timeouts, also reported on main in [issue #48](https://github.com/Mymayankyadav/lemma-browser/issues/48).
- After the attached chat accepts Send, the B18 fullscreen fixture waits for both the omnibox and keyboard to close and clicks the real Gecko button in the activity’s window. `testForegroundPrivateEntryUsesSeparateStrictRuntime` clicks the visible native button in the restored Personal browser for each private launch.
- The screenshot path retains the original compositor failure when ending its proof. The B34 JPEG fixture reports the request type and failing source location, including for refusals expected by its stale-frame and nested-scroll assertions.
- Starting two capture requests before the first painted could retire both proofs. The bridge now binds each pending request to its own proof. The Companion page-map test starts both requests together and requires the newer proof to seal, the older request to refuse, and a subsequent layout mutation to invalidate the sealed frame. Refusals report a bounded stage to the native host.
- An attached Live session used to start reading whole-page mark geometry every 250 ms before any draw, Send or view step needed it. On the B34 page under heavy CPU throttling, a queued text map took up to 4.1 seconds against the 3.2-second request deadline. Geometry polling now starts with a real geometry request and resets when the document retires. `idleLivePollsWaitForGeometryToBeRequestedOnThisDocument` checks the lifecycle. The whole-page chip and Send assertions remain in `testB34OnlyHttpsPageChipsReachTheFakeRelay`.
- The Companion fixtures now activate the visible list row through the focused dialog or popup’s item listener. This verifies that the menu accepted the named item before the test checks the resulting chip or topic.
- Gecko can allocate the cover’s transaction before the compositor acknowledges it. The native cover now waits for a trusted paint from its own window and for pending paint to finish before sealing. The actor test requires that a paint from a different window, an untrusted event, or a pending transaction cannot seal the cover. It also checks that any later transaction still invalidates the frame. The SecureFill fixture reports whether its synthetic page was requested, whether the browser was available and what the last page read returned when a field lookup times out.

## Verification

The Gradle wrapper checksum, `:testing:check`, and `:testing:jar` passed. Seven Companion Chromium tests and 37 Companion, drawing and Watch JVM tests passed locally. Android compilation stopped when the Cloud instance received HTTP 403 fetching the pinned GeckoView POM from Mozilla Maven.

The [full API 35 run](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48373262251) passed the APK budget and failed instrumentation. The [filtered run on 729cdeb6](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48381910358) passed Companion modes and Hand-off across Activity recreation. Redaction, HTTPS-only chips, local staging, and Send after a failed chat launch still failed on that head. BF5 integration and a green full run are pending.

The [filtered run on 465845d4](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48384323053) passed Send after a failed chat launch and B35 marks. The drawing and staging cases reached capture. JPEG redaction, a local element chip, a whole-page chip while listening, and the frozen drawing frame still failed on that head.

The [full run on 508fd2b4](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48386680042) passed the APK budget. Instrumentation stopped before compilation when Maven Central returned HTTP 429 for the Kotlin Android Gradle plugin. The independent JVM suite passed 38 tests after the Live polling regression was added.

The [device run on 2cc29410](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48388597549) passed the B18 fullscreen answer, B34 late Hand-off, and B34 HTTPS-only Live chip tests. The JPEG test reached a bitmap with all four markers and protected regions covered, then refused it on transaction verification. Element staging and B35’s frozen frame also failed on that head.

The [full API 35 run on 26a6c5a5](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48391384622) passed the APK budget and completed instrumentation with six failures. B30, SecureFill, the private and guest catalogue tests, and four of the five B40 cases passed. B34 passed whole-page and area JPEG capture, then refused the element frame on transaction verification. B35 passed the login and payment drawing routes before failing to freeze the scrollable page. The other failures were the B33 Library row menu, B34’s background-tab selection, B28 history and B40 fullscreen rotation.

For the scrollable B35 route, the fixture now waits for the new Gecko document's first contentful paint and the native omnibox and IME to close before long-pressing Ask. It checks that the drawing overlay opens and remains mounted until the first stroke. With the packaged extension in desktop Firefox, the same synthetic page produced all protected regions and stable drawing geometry across three reads.

- The B34 JPEG path now ends the transaction check once it obtains a bitmap with the four expected markers. It checks every mask pixel and checks the witnesses again on that same bitmap before encoding. The new bitmap assertions in `testB34GeckoJpegRedaction` show that an intact set of markers cannot authorize one uncovered password pixel. The timeout diagnostic distinguishes waiting for paint from waiting after a successful seal.
- When a background tab has a shell wrapper but has never opened Gecko, the tab picker now reads its stored initial address. Opened tabs still use their committed location. `testB34PickingDrawingAndAnotherTabStayLocal` selects the exact unopened book tab and verifies restoration of the original tab.
- `testB28HistoryAndSystemBack` observes the history callback used to populate the native dialog before opening it. Having an available Back button was insufficient, because the native home entry alone enables it. `testFullscreenRotationWithThePersonalBrowser` now taps the rendered fullscreen button inside the selected Gecko window after the omnibox and IME close.
- `testB33LibraryAccessibilityAndLastHourDeletion` matches the visible, clickable row's accessibility node to the actual native button in its library window before measuring its 48dp touch target. The former second lookup could run after the list recycled the row.
