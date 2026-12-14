## Mini browser error page (bug #78)

A site that cannot load in the mini browser (float or dock) used to leave the window blank. It showed the "Web address" placeholder and no error. The full shell drew its error page only in its own window.

`MiniTabBinding` now records the failure from `onLoadError`, shows the failed address, and keeps the failure until the next web page starts. The full shell's blank error document does not clear it. `MiniBrowserView` places the full browser's `browserErrorPage` over the mini page, with the same title, detail and **Try again**. Try again and the toolbar's reload button load the failed address again.

Covered by `MiniLoadFailureTest`. Back on the floating window is lemma-android #46.
