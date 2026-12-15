// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B47CompanionTabActionsTest {
    @Test fun seekIsAbsoluteAndRequiresRealFiniteSeekableMedia() {
        assertEquals(751.0, companionMediaSeekPosition(751.0, 1000.0, true)!!, 0.0)
        assertNull(companionMediaSeekPosition(751.0, 1000.0, false))
        assertNull(companionMediaSeekPosition(751.0, 750.0, true))
        assertNull(companionMediaSeekPosition(0.0, Double.POSITIVE_INFINITY, true))
        assertNull(companionMediaSeekPosition(Double.NaN, 1000.0, true))
        assertNull(companionMediaSeekPosition(-1.0, 1000.0, true))
    }

    @Test fun reopenSelectsTabInOriginalNamedGroupInOneCommit() {
        val changes = mutableListOf<TabSnapshot>()
        val tabs = ManualTabs(retainLastTab = true, save = { _, next -> changes.add(next) })
        val first = tabs.snapshot.selected!!
        tabs.openAddresses(listOf("https://example.com/video"))
        val closed = tabs.snapshot.selected!!
        val group = tabs.createGroup("Study", TabGroupColour.BLUE, listOf(first, closed))
        tabs.close(closed)
        val before = changes.size
        assertTrue(tabs.reopenAddress(closed, "https://example.com/video", group.id))
        assertEquals(before + 1, changes.size)
        val reopened = tabs.snapshot.tabs.single { it.id == tabs.snapshot.selected }
        assertEquals(group.id, reopened.groupId)
        assertEquals("https://example.com/video", reopened.address)
        assertEquals("Study", tabs.snapshot.groups.single().name)
        assertFalse(tabs.canReopenAddress(reopened.id, reopened.address!!, group.id))
        assertFalse(tabs.reopenAddress(closed, "https://example.com/video", "missing"))
    }
}
