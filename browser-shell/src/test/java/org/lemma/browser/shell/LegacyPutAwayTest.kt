// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class LegacyPutAwayTest {
    private val group = TabGroup("trail", "Library", TabGroupColour.GREEN, "leaf", false, 34, true)
    private val members = setOf("two", "four", "five")
    private fun page(id: String) = ManualTab(id, "https://example.invalid/$id", id, 10,
        groupId = group.id.takeIf { id in members })
    private val original = TabSnapshot(12, listOf("one", "two", "three", "four", "five").map(::page),
        "three", listOf(group))

    private fun packed(): TabSnapshot {
        val tray = ManualTabs(original, true, now = { 105L }).apply { lineLook = { true } }
        assertTrue(tray.putAway(members, group.id))
        return tray.snapshot
    }

    private fun twentyThree() = packed().let { it.copy(tabs = it.tabs + (1..21).map { i -> page("last-$i") }) }

    @Test fun startupAndLiveSwitchRestoreOriginalRowsAndGroupWithoutTouchOrSelection() {
        val stored = packed()
        for (alreadyOff in listOf(true, false)) {
            var on = !alreadyOff
            val writes = mutableListOf<TabSnapshot>()
            val model = ManualTabs(stored, true, save = { _, after -> writes.add(after) },
                newId = { error("Do not create a page") }, now = { error("Do not touch") }).apply { lineLook = { on } }
            if (on) assertFalse(model.reopenWhenOff())
            on = false
            assertTrue(model.reopenWhenOff())
            assertEquals(listOf(original.copy(revision = stored.revision + 1)), writes)
            assertSame(writes.single(), model.snapshot)
            assertFalse(model.reopenWhenOff())
            assertEquals(1, writes.size)
        }
    }

    @Test fun onlyFirstStoredPlaceFitsThenEachVacancyLetsOneMoreReturn() {
        val stored = twentyThree()
        val model = ManualTabs(stored, true)
        assertTrue(model.reopenWhenOff())
        assertEquals(24, model.snapshot.tabs.size)
        assertEquals(listOf("one", "two", "three"), model.snapshot.tabs.take(3).map { it.id })
        assertEquals(listOf("four", "five"), model.snapshot.parked.map { it.value.id })
        assertEquals(stored.allPages(), model.snapshot.allPages())
        assertEquals(listOf(group), model.snapshot.groups)
        assertEquals(stored.selected, model.snapshot.selected)
        assertFalse(model.reopenWhenOff())
        model.close("two")
        assertTrue(model.reopenWhenOff())
        assertEquals(listOf(group), model.snapshot.groups)
        assertEquals(group.id, model.snapshot.tabs.single { it.id == "four" }.groupId)
        assertEquals("five", model.snapshot.parked.single().value.id)
        model.close("last-21")
        assertTrue(model.reopenWhenOff())
        assertEquals(24, model.snapshot.tabs.size)
        assertEquals(stored.selected, model.snapshot.selected)
        assertTrue(model.snapshot.parked.isEmpty())
    }

    @Test fun backOnMakesOverflowAvailableThroughPutAwayAgainWithoutOpeningIt() {
        val model = ManualTabs(twentyThree(), true)
        assertTrue(model.reopenWhenOff())
        model.lineLook = { true }
        model.close("last-21")
        val old = model.snapshot
        assertFalse(model.reopenWhenOff())
        assertSame(old, model.snapshot)
        assertTrue(model.bringBack(setOf("four")))
        assertEquals("five", model.snapshot.parked.single().value.id)
        assertEquals(old.selected, model.snapshot.selected)
    }

    @Test fun fullWindowKeepsEntireGroupStoredAndDoesNotWrite() {
        val full = twentyThree().let { it.copy(tabs = it.tabs + page("last-22")) }
        val model = ManualTabs(full, true, save = { _, _ -> error("No room") })
        assertFalse(model.reopenWhenOff())
        assertSame(full, model.snapshot)
        assertEquals(group, model.snapshot.parkedGroups.single().value)
    }

    @Test fun noParkedEntriesAreByteForByteUnchangedAndPrivateStaysSeparate() {
        val model = ManualTabs(original, true, save = { _, _ -> error("No write") })
        model.initialize()
        assertFalse(model.reopenWhenOff())
        assertSame(original, model.snapshot)
        val privateTray = ManualTabs(packed(), false)
        assertFalse(privateTray.reopenWhenOff())
        assertTrue(privateTray.snapshot.groups.isEmpty())
        assertTrue(privateTray.snapshot.parked.isEmpty())
    }

    @Test fun failedSaveRetainsEveryParkedRow() {
        val initial = packed()
        val model = ManualTabs(initial, true, save = { _, _ -> throw IOException() })
        assertThrows(IOException::class.java) { model.reopenWhenOff() }
        assertSame(initial, model.snapshot)
    }
}
