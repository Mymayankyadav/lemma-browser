## B44 · Tablet browser fixes before the v12 release (#86, #87, #88, #89)

Agent: `owner-setup-control`. Spec: lemma-control `specs/B44.md`. Found by the final emulator walk (lemma-android run 49074851205, kit 07fc742). All of it is behind `v12Look`, except #86 and #87, which are fixes for every look.

### #86 · Crash `NullHandle() [T = mozilla::widget::EventDispatcher]`

- **Cause.** Each page holds extension ports: the favicon reader (`TabIconConnection`), inline video (`TabInlineVideo`) and the menu target reader. `closeBrowser()` asked their peers to close and then closed the GeckoSession at once. The peer's disconnect was still queued on the UI thread, so `WebExtension$Port.disconnected` shut down an EventDispatcher whose native object had gone with the session. The tablet hits it because windows close and reopen there while all three connections are live.
- **Fix.** `PortDrain` (browser-shell/tabs) tracks each port from `onConnect` to `onDisconnect`. `closeBrowser()` retires every connection (`TabIconConnection.retire()` is new) and closes the session only when the last port has disconnected, or after 1 s so a silent peer cannot keep a session open.
- **Test.** `PortDrainTest`: the session closes only after every port has disconnected, a timeout closes once, a disconnect during retirement closes once. The device walk is the check on the real crash.

### #87 · "Open in mini browser" twice in the Menu

- **Cause.** The host added its own row with another id and the reserved row's label next to the reserved `tab.mini` row; the registry listed both.
- **Fix.** `MenuRegistry.actions` drops a later row whose label repeats an earlier one in the same menu, so the reserved row (icon, hook) stays.
- **Test.** `B44TabletBrowserTest.noMenuListsTwoRowsWithTheSameLabel` and `theLinkMenuHasNoRepeatedLabelEither`.

### #88 · Tablet Menu (frame native-browser-menu-ipad)

On a wide screen with the v12 look the page Menu is the 388 wide card (544 high, or the window inside its margins): tiles Save page (the Bookmark action, keeps its saved state and TalkBack state), Copy link, Find and Reload, then chevron rows Bookmarks, History, Downloads, Pinned answers, Browsing memories, Drive tasks and Back to workspace. Every tile and row runs the registry action of the same name; ids, TalkBack names and the 48 dp floor are kept (tiles are 64 high). The layout is `V12TabletMenu.layout`, tested in `B44TabletBrowserTest`.

- **Copy link.** The registry has no page-address row, so the tile copies the page address with the kit's own `copyText`, as the link menu's Copy link does.
- **Open field film** is a control of the frame's sample page, not a browser action: not drawn.
- Actions the frame does not show (New tab, Share, Reader view, Settings and the rest) follow under the card in their groups, so nothing is lost on a tablet. The phone Menu is unchanged.

### #89 · Tablet sidebar and rail (frame native-toolbar-ipad)

- Sidebar: a Personal/Private switch on top, using the tab switcher's own action; Library (Bookmarks, History, Downloads); Assistant (Pinned answers, Browsing memories, Drive tasks); Back to workspace pinned at the bottom.
- Rail: the Lemma mark and the + (Capture) button on top, then Today, Study, Calendar, Life, Progress with none highlighted (the walk showed Life highlighted).
- Capture runs `ManualTabView.captureRequested`, a host callback like `workspaceDestination`. It is unset by default, and the button then does nothing.
- Not matched: the frame's Today badge (23) is app data; the sidebar icons are the closest of the kit's v12 set (the frame draws a pin, a sparkle and a steering wheel).
