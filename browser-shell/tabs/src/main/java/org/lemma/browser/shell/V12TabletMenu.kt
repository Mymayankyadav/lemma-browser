// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.chrome.V12Icon

/**
 * B44 (#88, frame native-browser-menu-ipad): on a wide screen the page Menu is a card with four tiles (Save page,
 * Copy link, Find, Reload) over rows with chevrons (Bookmarks, History, Downloads, Pinned answers, Browsing memories,
 * Drive tasks, Back to workspace). Every tile and row runs the registry action of the same name. The frame's
 * "Open field film" is a row of the sample page's own content, not a browser action, so the kit has none to run.
 * Actions the frame does not show stay reachable under the card, in their groups.
 */
internal object V12TabletMenu {
    /** The tile that copies the page address. It is the sheet's own tile: the registry has no page-address row. */
    const val COPY_LINK = "page.copy-link"

    /** The frame's tiles, in order: Save page (the Bookmark action), Copy link, Find, Reload. */
    val TILES = listOf(MenuIds.Bookmark, COPY_LINK, MenuIds.FindInPage, MenuIds.Reload)

    /** The frame's rows, in order. */
    val ROWS = listOf(
        MenuIds.Bookmarks, MenuIds.History, MenuIds.Downloads, MenuIds.PinnedAnswers,
        MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.BackToWorkspace,
    )

    val TILE_ICONS = mapOf(
        MenuIds.Bookmark to V12Icon.BOOKMARK, COPY_LINK to V12Icon.SHARE,
        MenuIds.FindInPage to V12Icon.SEARCH, MenuIds.Reload to V12Icon.RELOAD,
    )

    fun rowIcon(id: String): V12Icon = when (id) {
        MenuIds.Bookmarks -> V12Icon.BOOKMARK
        else -> v12MenuIcon(id) ?: V12Icon.CHEVRON_RIGHT
    }

    /** What the card draws, from the actions the registry offers for this page. */
    data class Layout(val tiles: List<String>, val rows: List<String>, val rest: List<MenuAction>)

    fun layout(actions: List<MenuAction>, canCopyLink: Boolean): Layout {
        val offered = actions.map(MenuAction::id).toSet()
        val tiles = TILES.filter { if (it == COPY_LINK) canCopyLink else it in offered }
        val rows = ROWS.filter { it in offered }
        val used = (tiles + rows).toSet()
        return Layout(tiles, rows, actions.filter { it.id !in used })
    }
}
