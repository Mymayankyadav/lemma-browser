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
