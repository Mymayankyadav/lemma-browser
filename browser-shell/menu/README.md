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

The menu extension ships in the shell’s `assets/lemma-owner-menu/` directory. The Personal download observer has its own manifest and permissions in `res/raw/`. Navigation starts independently of the menu delegate. A privileged Gecko window actor retains the element from a trusted context event. The content script opens its native port on the first such message and owns port shutdown on pagehide or a close request from the shell. For a second touch hold on the same live image, the actor can recover Gecko 145's missing context event if the gesture finishes without a normal event. The owner UI still opens through Gecko's `ContentDelegate`. The isolated transport accepts a fixed set of commands, with no script, selector, arbitrary request URL or request body.

The actor uses native decoder container type, encryption state and current-source checks. Gecko confirms fullscreen for the selected element before Android PiP. Context downloads preserve the originating document principal, cookie jar and tracking protection. A bounded prefix check runs before disk staging, and the owner confirms the download. The same check guards the initial attachment from a menu-opened tab. Ordinary attachment navigations use the existing owner confirmation directly. Transfer cancellation is scoped to its native request, and replacement settles the older request immediately. Copy and Share rasterize the already-decoded image without refetching it.

B30's “Search with…” action makes an anonymous headers-only probe in the originating Gecko profile. Every DNS answer must be globally public, and the HTTPS peer must match those answers. Redirects, cache, cookies and authentication prompts are disallowed. A blocked or unverifiable probe cannot open a provider. The module does not expose cookies, authorization headers or network-address evidence.

`tests/b30/menu-engine.test.mjs` exercises the packaged actor. The device fixtures cover real callbacks, cookie-protected image and link actions, ordinary gzip attachments, direct WAV without a fixture classifier, blocked encrypted downloads, inline playback and looping, PiP, Private exclusions and accessibility.

## Image provenance

Canary hosts install `BrowserProvenance` with the owner's live rule binding, an audit destination, and actions for opening a source and saving a note. The B30 `FindImageSource` hook calls `findSource(ProvenanceSelection.Page(context))`. The selected page supplies the retained image address and local context. The `ai:public` run checks that address before sending it to an engine.

Other owner-visible entries can call the same `findSource` method with a page selection or a `ProvenanceSelection.File(uri)` from the system picker. B37 presents the Lens upload prompt for each local image run. Hosts call `stop` when the owner-visible surface pauses and `close` on removal. `ProvenanceImages.forChat` re-encodes selected pixels as a size-bounded JPEG.

The canary declares `org.lemma.browser.core.ProvenanceService` as a non-exported service in the `:lemma_provenance` process. Embedding hosts that install this feature need the same declaration for public-image checks, publisher reads and the consented upload.
