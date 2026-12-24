// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.ManualTab
import org.lemma.browser.shell.ManualTabs
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.manualTabStartAddress

class ChromeNavigationTest {
    @Test fun historyMenuUsesRealIndexesAndTheNearestEntriesFirst() {
        val state = NavigationState().apply {
            entries = listOf(entry(0), entry(2), entry(3), entry(4), entry(6))
            currentIndex = 3
            canGoBack = true
            canGoForward = true
        }
        assertEquals(listOf(2, 0), state.list(back = true, homeTitle = "New tab").map { it.index })
        assertEquals(listOf(4, 6), state.list(back = false, homeTitle = "New tab").map { it.index })
    }

    @Test fun nativeHomeIsBeforeTheFirstWebEntryAndClearsForwardOnNewNavigation() {
        val state = NavigationState().apply {
            hasNativeHome = true
            entries = listOf(entry(0))
            currentIndex = 0
            recordLocation(entry(0).address)
        }
        assertTrue(state.canMove(back = true))
        assertTrue(state.list(back = true, homeTitle = "New tab").single().isHome)
        assertFalse(state.canMove(back = false))

        state.atNativeHome = true
        assertFalse(state.canMove(back = true))
        assertTrue(state.canMove(back = false))
        assertEquals(listOf(entry(0)), state.list(back = false, homeTitle = "New tab"))

        state.resetWebHistory()
        assertFalse(state.canMove(back = false))
        assertTrue(state.hasNativeHome)
    }

    @Test fun sidewaysSwitchHonorsTheSelectedTabsNeighborsWithoutWrapping() {
        val tabs = ManualTabs(retainLastTab = true, newId = listOf("first", "middle", "last").iterator()::next)
        tabs.open()
        tabs.open()
        tabs.selectAdjacent(1)
        assertEquals("last", tabs.snapshot.selected)
        tabs.selectAdjacent(-1)
        assertEquals("middle", tabs.snapshot.selected)
        tabs.selectAdjacent(-1)
        tabs.selectAdjacent(-1)
        assertEquals("first", tabs.snapshot.selected)
    }

    @Test fun groupedNativeHomeKeepsItsIdentityThroughCloseAndUndo() {
        var now = 10L
        val tabs = ManualTabs(retainLastTab = true, now = { now }, newId = listOf("start", "home").iterator()::next)
        tabs.pin("start", true)
        now = 20L
        tabs.open(nativeHome = true)
        val group = tabs.createGroup("Reading", TabGroupColour.BLUE, listOf("home"))
        val undo = checkNotNull(tabs.closeGroup(group.id))
        assertEquals("start", tabs.snapshot.selected)
        assertTrue(tabs.restore(undo))

        val restored = tabs.snapshot.tabs
        assertEquals(listOf("start", "home"), restored.map(ManualTab::id))
        assertEquals("home", tabs.snapshot.selected)
        assertEquals(group.id, restored.last().groupId)
        assertEquals(20L, restored.last().lastTouchedAt)
        assertNull(manualTabStartAddress(restored.last(), "https://example.test/"))
    }

    @Test fun forwardFromHomeUsesTheFirstEntryEvenAfterJumpingFromTheEnd() {
        val state = NavigationState().apply {
            hasNativeHome = true
            recordLocation(entry(0).address)
            entries = listOf(entry(0), entry(1), entry(2))
            currentIndex = 2
            atNativeHome = true
        }
        assertEquals(entry(0), state.forwardJumpFromHome(entry(2).address))
        state.atNativeHome = false
        assertNull(state.forwardJumpFromHome(entry(2).address))
    }

    @Test fun forwardFromHomeUsesTheFirstDocumentWhileGeckoHistoryLagsBehindLocation() {
        val catalogue = entry(0)
        val book = entry(1)
        val state = NavigationState().apply {
            hasNativeHome = true
            recordLocation(catalogue.address)
            recordLocation(book.address)
            atNativeHome = true
        }
        // The location changed to the book but no history snapshot has arrived yet.
        assertEquals(catalogue.index, state.forwardJumpFromHome(book.address)?.index)
        assertEquals(catalogue.address, state.forwardJumpFromHome(book.address)?.address)

        // The first snapshot still has the catalogue selected. The live document is the book.
        state.entries = listOf(catalogue)
        state.currentIndex = catalogue.index
        assertEquals(catalogue, state.forwardJumpFromHome(book.address))
        assertNull(state.forwardJumpFromHome(catalogue.address))

        // A later visit to the same URL still has a real Back entry.
        state.canGoBack = true
        assertEquals(catalogue, state.forwardJumpFromHome(catalogue.address))
        state.entries = listOf(catalogue, catalogue.copy(index = 1))
        state.currentIndex = 1
        assertEquals(catalogue, state.forwardJumpFromHome(catalogue.address))

        state.resetWebHistory()
        assertNull(state.forwardJumpFromHome(book.address))
    }

    @Test fun scrollNeedsSustainedMotionAndRevealsChromeAtTheTop() {
        val scroll = ChromeScroll(threshold = 16)
        assertNull(scroll.update(8))
        assertTrue(scroll.update(17) == true)
        assertNull(scroll.update(14))
        assertNull(scroll.update(19))
        assertNull(scroll.update(10))
        assertFalse(scroll.update(0)!!)
        assertFalse(scroll.scrollingDown)
    }

    @Test fun selectingAScrolledTabDoesNotTreatUpwardMotionAsDownward() {
        val scroll = ChromeScroll(threshold = 16)
        assertTrue(scroll.update(800) == true)
        scroll.resetMovement()
        assertFalse(scroll.update(780)!!)
    }

    @Test fun pictureStripsAndRestoreKeepTheToolbarStillUntilTheNextGesture() {
        val scroll = ChromeScroll(threshold = 16)
        assertNull(scroll.update(9))
        for (y in listOf(0, 574, 1148, 1722, 2296, 2400, 9)) {
            assertNull(scroll.update(y, picture = true))
            assertEquals(y == 0, scroll.atTop)
            assertFalse(scroll.scrollingDown)
        }
        assertNull(scroll.update(24))
        assertEquals(true, scroll.update(25))
        assertEquals(false, scroll.update(0))
    }

    private fun entry(index: Int) =
        NavigationState.Entry(index, "https://tab-history.example.invalid/page-$index", "Page $index")
}
