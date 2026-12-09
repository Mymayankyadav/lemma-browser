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

## Verification

The Gradle wrapper checksum, `:testing:check`, and `:testing:jar` passed on the initial integration. Gradle reached Android compilation but this Cloud instance received HTTP 403 fetching the pinned GeckoView POM from Mozilla Maven. Device results and BF5 integration are pending.
