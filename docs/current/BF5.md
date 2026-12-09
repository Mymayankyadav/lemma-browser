# BF5 · Wave 8 landing

The branch starts at main `84d19858`. Seven non-fast-forward merges preserve the member histories.

| Member | PR | Member head |
| --- | --- | --- |
| BB42 · Payment handover race | #44 | 6b34def |
| BB43 · Bookmark star and snackbar Edit | #46 | 0a76d1e |
| B39 · Mini browser view kit | #32 | 48a08fb |
| B32 · Site information and permissions | #30 | fce0ddc |
| B36 · Save options for media | #37 | 0c7b78b |
| B31 · Page tools | #35 | 71c11f3 |
| B37 · Image provenance | #38 | 3ff8540 |

## Merge resolutions

- B32 · In B29TabView.kt, use B32's site dialog, homepage and settings lifecycle, keep BB43's displayed bookmark state, and run both B39 media cleanup and B32 settings cleanup. FixtureTest.java retains both sets of test methods.
- B36 · In B29TabView.kt, keep the integrated homepage, settings and mini-tab lifecycle alongside the incoming media hooks. In B30MenuFixture.kt, keep both the scroll-to-menu-row and dialog-button helpers. MainActivity.kt dispatches both the browser leave hint and media foreground transitions.
- B31 · In browser-shell/build.gradle, configure settings sources and Reader assets. Keep B32's settings-aware fallback ManualTabView.kt. In B29TabView.kt, retain settings, mini tabs and Reader lifecycle, closing each page's tools on release. FixtureTest.java keeps both sets of device tests and checks the chooser payload after selecting the Android share action. The B30 menu-engine fixture keeps frame targeting and its existing media assertions.
- B37 · B29TabView.kt retains homepage handling, conditional bookmark writes, popup binding and mini-tab session ownership alongside provenance actions. The owner-menu background script registers media messages and provenance connections independently. Keep both routes in the menu-engine test environment. MainActivity.kt and its manifest retain media and provenance components, the web intent filter and singleTop behavior.

## Fixes and verification

- BB43 · The combined Kotlin build exposed a missing import for the bookmark snapshot used by the snackbar and Edit handler. Restore the BB43 model import for both debug and release shell compilation.
- B37 · The previous unit-lint run reported two WrongThread errors. Dispatch extension binding and upload preparation to Android's main looper and recheck operation lifetime there. The regression check is `:browser-core:lintDebug`.
- The B30 and provenance background fixtures now supply both WebExtension event surfaces used by the combined script. Their assertions exercise frame targeting and non-private image routing.
- B31/B39 · The embedded shell resolves its pinned B31 dependencies without relying on the embedding build's version catalog. The B39 external consumer's `verifyPinnedMiniSources` passed.
- B31/B40 · Register B40's debug-only activity in the sample debug overlay. Both shell manifest variants now retain the B31 shortcut activity, private playback service, wake lock permission and TTS query. The generated manifests were checked after `:browser-shell:processDebugManifest :browser-shell:processReleaseManifest`.
- B31/B32 · The tabbed shell lets the focused page apply per-site zoom with Android's font scale. The fallback shell observes global zoom preferences. `testB31ReaderFindZoomAndQrAccessibility` now checks the selected site's zoom after a background policy update. `testB32SettingsRegisterPageToolsForTheSelectedDocument` checks the registered Reader switch and opens the selected page's QR code. Translation settings show downloaded sizes when Gecko reports support.
- B31/B29 · In run 48377259462 the direct-open fixture reached the second private tab, then failed when returning to Personal. The instrumentation step timed out during the 200% lock-label fixture. On the pre-B31 build, the shell manifest merger used the tabs manifest. On B31 and the first BF5 head, it used the fallback manifest even though the Kotlin source set still contained the tab switcher. This lost the private activity's separate task affinity and singleTask mode. Backgrounding Private could therefore also background Personal. B31 now adds the generated Reader files to the main assets source set and runs their generator during the shell's pre-build task so packaging and lint both wait for them. This allows the host to finish registering its manifest and menu assets before AGP takes the variant's inputs. Both generated manifests now declare the retained private task and the B31 components. The direct-open fixture also checks Android's installed activity attributes. Its navigation, tab-count and focus assertions and the lock-label and owner-tap fixtures still run in full.
- The first Ready gate on the corrected Private manifest caught an undeclared Reader asset input for `:browser-shell:generateDebugLintModel`. The shared pre-build dependency covers both variants' lint models and asset merges. [Gate diagnostic](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48394011267/job/148625322580)
- Hosted unit-lint passed on the Reader dependency fix at `4e436036`. [Build, JVM tests and lint](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48395997185/job/148632450192)
- B39 · Mini sends the original response stream through the browser download controller. With “Ask where to save” enabled, Android's Create document picker supplies the destination. The shared record holds the published name and URI. The snackbar and Library use the same Open action and file-risk check. `testB39MiniDownloadUsesPickerAndSharedLibrary` names a file in the real picker, opens it from the mini snackbar, reads its bytes and verifies the row in the full Downloads list.
- B32/B39 · The live session retains its site permission settings across a transfer. The current surface supplies the foreground check and prompt host. Transferring dismisses any pending prompt. `testB32CameraSettingDeniesLiveFixture` and `testB32MicrophoneOffStopsExistingCapture` exercise Off in both views and return to the full browser during a mini Ask prompt. Both verify that the original document receives the denial.
- Local checks · Wrapper checksum passed, as did `:testing:check` (including all ten provenance checks with the JVM report), both shell manifest builds, the standalone pinned consumer and the affected browser fixtures. The full local unit-lint command stopped resolving the pinned GeckoView POM at `:browser-core:compileDebugKotlin` with HTTP 403 from the environment proxy. The arm64 APK budget passed on 548d8b83. On API 35 at `912b5ce6`, all three targeted tests passed with zero skipped: `testB29PrivateDirectOpenRetainsTabsAlongsideNativeHome`, `testB29PrivateLockLabelsAndStateAtTwoHundredPercent` and `testB24PaymentHandoverOpensChooserOnlyFromOwnerTap`. [Selected device results](https://github.com/Mymayankyadav/lemma-browser/actions/runs/48391996423/job/148618632934)
