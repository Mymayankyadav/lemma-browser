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

- B37 · The previous unit-lint run reported two WrongThread errors. Dispatch extension binding and upload preparation to Android's main looper and recheck operation lifetime there. The regression check is `:browser-core:lintDebug`.
- The B30 and provenance background fixtures now supply both WebExtension event surfaces used by the combined script. Their assertions exercise frame targeting and non-private image routing.
- Combined local unit-lint and device verification are in progress. B31's historical private-tray failure and the subsequent lock-label timeout require device evidence.
