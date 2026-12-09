# Browser menu registration

`ManualTabView` owns the menu sheet, the long-press sheets, and the selection toolbar. Its `menuHost` and `menuRegistry` are configured on the owner UI thread. The registry uses the current callback and visibility predicate when resolving an action and when dispatching it. A missing callback leaves its row out of the menu.

## Reserved rows

Register an existing `MenuIds` slot to keep its position and label. An optional predicate can gate it on the current browser state.

```kotlin
browserView.menuRegistry.register(MenuIds.Zoom, visible = ::zoomAvailable) { context ->
    showZoomControls(context)
}
```

Use the `MenuHost` callback for a typed hook. Assign `null` when that capability goes away.

| Callback | Payload |
| --- | --- |
| `makeCard`, `highlight` | `MenuQuote` with the selected `quote`, page `url`, and `title` |
| `askAbout` | `MenuAskRequest` with the target context and `ASK`, `EXPLAIN`, or `DEFINE` intent |
| `openInMiniBrowser` | `MenuMiniBrowserRequest` with the page or link context and `preview` for the half-height view |
| `saveToLemma`, `findImageSource` | `MenuContext` with the image source and page metadata |
| `saveOptions` | `MenuContext` for a media page or the long-pressed media element |
| `researchThis`, `watchWithClaude`, `letClaudeDrive`, `whatClaudeSaw`, `backToWorkspace` | `MenuContext` for the current page |
| `clearData` | The requested range of 15 minutes, with data type selection and confirmation owned by the host |

`classifyMedia` can supply verified source metadata for an element. The copy action requires a verified direct HTTP(S) file. `MenuMediaSource.fromUrl` recognizes known stream formats and accepts a protection signal. `isVerifiedDirectFile` is for metadata that establishes the source is direct and clear. `defaultImageSearch` sets the first provider in the image search chooser.

## Additional rows

```kotlin
browserView.menuRegistry.register(
    MenuTarget.PAGE,
    MenuAction("example.page.tool", MenuGroup.THIS_PAGE, "Page tool") { context ->
        showPageTool(context)
    },
)
```

An additional action uses a feature-owned ID and appears after the group's reserved rows. It is personal by default. Use `privateAllowed = true` only for a control designed for private browsing. Private page extensions are limited to the icon row, Tabs, and This page. Call `unregister(id)` to withdraw a registered action.

## Tests

Run the registry suite with `./gradlew :browser-shell:testDebugUnitTest --tests '*B30MenuRegistryTest'`. An SDK-free check of the exact production model is available with `python3 tests/b30/run-jvm-tests.py /path/to/pinned-jars`. The script validates supplied jar checksums against Gradle's verification metadata. The sample fixture also exercises the owner UI and Gecko delegates in `full-e2e`.

## Native element and resource bridge

The packaged `res/raw` extension is installed into the existing foreground Gecko runtime before the first web navigation. A privileged Gecko window actor retains only an element from a trusted context event. The isolated transport has a closed command vocabulary; it accepts no script, selector, arbitrary request URL or request body. Menus and playback controls remain Android views. The actor uses native decoder container type, encryption state and current-source checks; fullscreen is confirmed for the chosen element before Android PiP. Downloads use the document principal, cookie-jar and tracking-protection settings, a prefix check before disk staging, bounded chunk transfer and native download confirmation. The same media prefix fence covers attachments received when a menu-opened tab navigates. Transfer cancellation is scoped to its native request, and replacement settles the older request immediately. Copy/share rasterizes the already-decoded selected image without refetching it. Reverse-image search makes its anonymous headers-only probe in the originating Gecko profile. Every DNS answer must be globally public, the actual HTTPS peer must match those answers, and redirects, cache, cookies and auth prompts are disallowed. A blocked or unverifiable probe cannot open a provider. The module does not expose cookies, authorization headers or network-address evidence.

`tests/b30/menu-engine.test.mjs` exercises the actual actor. The two B30 device fixtures verify real callbacks, cookie-protected image/link actions, the direct WAV without a fixture classifier, blocked encrypted downloads, inline playback/looping, PiP, private exclusions and text/accessibility behavior.

## Image provenance

Canary hosts install `BrowserProvenance` with an audit destination and owner actions for opening a source and saving a note. It binds `FindImageSource` to the element selected by the owner. The Companion can call `fromImageSuggestion` or `fromImageChip` with its image menu context, or `fromLocalImageChip` with the URI from the system picker. A host should call `stop` when it loses its owner-visible surface and `close` on removal. `ProvenanceImages.forChat` returns a fresh, size-bounded JPEG from selected pixels.
