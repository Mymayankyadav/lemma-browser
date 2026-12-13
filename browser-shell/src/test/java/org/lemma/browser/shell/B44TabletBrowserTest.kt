// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.chrome.V12Icon

/** B44 · the tablet browser: the Menu (#87, #88) and the sidebar and rail (#89). */
class B44TabletBrowserTest {
    private val page = MenuContext(MenuTarget.PAGE, isPrivate = false, url = "https://example.invalid/lesson", title = "Lesson")

    private fun registry(withHostDuplicate: Boolean): MenuRegistry {
        val registry = MenuRegistry()
        registry.host.openInMiniBrowser = { }
        registry.host.backToWorkspace = { }
        listOf(
            MenuIds.Bookmark, MenuIds.Reload, MenuIds.NewTab, MenuIds.Bookmarks, MenuIds.History, MenuIds.Downloads,
            MenuIds.FindInPage, MenuIds.PinnedAnswers, MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.Settings,
        ).forEach { registry.register(it) { } }
        if (withHostDuplicate) {
            // What a host's own transfer row looked like: another id, the reserved row's label.
            registry.register(MenuTarget.PAGE, MenuAction("host.transfer-personal-tab", MenuGroup.TABS, "Open in mini browser") { })
        }
        return registry
    }

    @Test fun noMenuListsTwoRowsWithTheSameLabel() {
        val actions = registry(withHostDuplicate = true).actions(page)
        val labels = actions.map { it.label }
        assertEquals(labels.distinct(), labels)
        assertEquals(1, labels.count { it == "Open in mini browser" })
        // The reserved row, with its icon and hook, is the one that stays.
        assertTrue(MenuIds.OpenPageInMiniBrowser in actions.map(MenuAction::id))
        assertFalse("host.transfer-personal-tab" in actions.map(MenuAction::id))
    }

    @Test fun theLinkMenuHasNoRepeatedLabelEither() {
        val registry = registry(withHostDuplicate = false)
        registry.host.askAbout = { }
        val link = page.copy(target = MenuTarget.LINK, linkUrl = "https://example.invalid/a", linkText = "A")
        val labels = registry.actions(link).map { it.label }
        assertEquals(labels.distinct(), labels)
    }

    @Test fun theWideMenuIsTheFramesFourTilesThenItsRowsInOrder() {
        val actions = registry(withHostDuplicate = false).actions(page)
        val layout = V12TabletMenu.layout(actions, canCopyLink = true)
        assertEquals(listOf(MenuIds.Bookmark, V12TabletMenu.COPY_LINK, MenuIds.FindInPage, MenuIds.Reload), layout.tiles)
        assertEquals(
            listOf(MenuIds.Bookmarks, MenuIds.History, MenuIds.Downloads, MenuIds.PinnedAnswers,
                MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.BackToWorkspace),
            layout.rows,
        )
        // Nothing the frame leaves out is lost: it follows under the card.
        assertTrue(MenuIds.NewTab in layout.rest.map(MenuAction::id))
        assertTrue(MenuIds.Settings in layout.rest.map(MenuAction::id))
        assertTrue(layout.rest.none { it.id in layout.tiles || it.id in layout.rows })
    }

    @Test fun aRowTheMenuHidesIsNotDrawnAndCopyLinkNeedsAnAddress() {
        val layout = V12TabletMenu.layout(emptyList(), canCopyLink = false)
        assertTrue(layout.tiles.isEmpty() && layout.rows.isEmpty() && layout.rest.isEmpty())
        val some = V12TabletMenu.layout(listOf(MenuAction(MenuIds.Reload, MenuGroup.ICONS, "Reload") { }), canCopyLink = true)
        assertEquals(listOf(V12TabletMenu.COPY_LINK, MenuIds.Reload), some.tiles)
    }

    @Test fun everyTileAndRowHasAnIcon() {
        V12TabletMenu.TILES.forEach { assertTrue(it, it in V12TabletMenu.TILE_ICONS) }
        assertEquals(V12Icon.BOOKMARK, V12TabletMenu.rowIcon(MenuIds.Bookmarks))
        V12TabletMenu.ROWS.forEach { assertTrue(it, v12MenuIcon(it) != null) }
    }

    @Test fun theSidebarIsLibraryThenAssistantWithBackToWorkspacePinned() {
        val offered = V12TabletMenu.ROWS.toSet()
        val shape = V12TabletSidebar.layout(offered)
        assertEquals(
            listOf(MenuIds.Bookmarks, MenuIds.History, MenuIds.Downloads),
            shape.sections[0].second.map { it.first },
        )
        assertEquals(
            listOf(MenuIds.PinnedAnswers, MenuIds.BrowsingMemories, MenuIds.DriveTasks),
            shape.sections[1].second.map { it.first },
        )
        assertTrue(shape.footer)
        assertFalse(V12TabletSidebar.layout(setOf(MenuIds.History)).footer)
        assertEquals(1, V12TabletSidebar.layout(setOf(MenuIds.History)).sections.size)
    }

    @Test fun theRailHighlightsNoDestinationWhileInTheBrowser() {
        assertNull(V12TabletSidebar.CURRENT)
        assertTrue(V12TabletSidebar.RAIL.none { it.first == V12TabletSidebar.CURRENT })
        assertEquals(56, V12TabletSidebar.CAPTURE)
    }
}
