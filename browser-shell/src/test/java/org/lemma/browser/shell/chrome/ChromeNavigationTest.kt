// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.ManualTabs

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
            hasWebPage = true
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

    @Test fun forwardFromHomeUsesTheFirstEntryEvenAfterJumpingFromTheEnd() {
        val state = NavigationState().apply {
            hasNativeHome = true
            hasWebPage = true
            entries = listOf(entry(0), entry(1), entry(2))
            currentIndex = 2
            atNativeHome = true
        }
        assertEquals(entry(0), state.firstForwardEntryFromHome())
        state.atNativeHome = false
        assertNull(state.firstForwardEntryFromHome())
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

    private fun entry(index: Int) =
        NavigationState.Entry(index, "https://tab-history.example.invalid/page-$index", "Page $index")
}
