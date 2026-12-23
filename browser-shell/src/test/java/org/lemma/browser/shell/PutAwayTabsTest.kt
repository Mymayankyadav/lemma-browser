// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test

class PutAwayTabsTest {
    private fun page(id: String, group: String? = null) =
        ManualTab(id, "https://$id.invalid/page", id, 100L, groupId = group)

    private val initial = TabSnapshot(
        1L, listOf(page("one"), page("two", "study"), page("three"), page("four", "study")), "two",
        listOf(TabGroup("study", "Sessions", TabGroupColour.BLUE, "work", false, 65L, true)),
    )

    private fun createTray(snapshot: TabSnapshot = initial, privateMode: Boolean = false, line: Boolean = true) =
        ManualTabs(snapshot, retainLastTab = !privateMode, now = { 200L }).apply { lineLook = { line } }

    @Test fun movedGroupSurvivesRestartAndReturnsInOrderWithoutSelectingItsFirstPage() {
        val tray = createTray()
        val ids = setOf("two", "four")
        assertTrue(tray.putAway(ids, "study"))
        val stored = tray.snapshot
        assertEquals(listOf("one", "three"), stored.tabs.map { it.id })
        assertEquals("three", stored.selected)
        assertTrue(stored.groups.isEmpty())
        assertTrue(stored.recentlyClosed.isEmpty())
        assertEquals(initial.groups, stored.allGroups())
        assertEquals(initial.tabs, stored.allPages())
        assertEquals(200L, stored.parkedGroups.single().putAwayAt)
        assertEquals(listOf(1, 3), stored.parked.map { it.position })
        assertEquals(listOf(200L, 200L), stored.parked.map { it.putAwayAt })
        val reopened = createTray(stored)
        assertTrue(reopened.bringBack(ids, "study"))
        val active = reopened.snapshot
        assertEquals(initial.tabs.map { if (it.id in ids) it.copy(lastTouchedAt = 200L) else it }, active.tabs)
        assertEquals("three", active.selected)
        assertEquals(initial.groups, active.groups)
        assertTrue(active.parked.isEmpty())
        assertTrue(active.parkedGroups.isEmpty())
        assertFalse(reopened.bringBack(ids, "study"))
    }

    @Test fun movesAtDifferentTimesKeepTheOriginalInterleavedOrder() {
        val tray = createTray()
        assertTrue(tray.putAway(setOf("three")))
        assertTrue(tray.putAway(setOf("two", "four"), "study"))
        assertEquals(initial.tabs, tray.snapshot.allPages())
        assertTrue(tray.bringBack(setOf("three")))
        assertEquals(listOf("one", "three"), tray.snapshot.tabs.map { it.id })
        assertTrue(tray.bringBack(setOf("two", "four"), "study"))
        assertEquals(initial.tabs.map { it.id }, tray.snapshot.tabs.map { it.id })
    }

    @Test fun staleOrPartialRequestsLeaveTheWholeStateUntouched() {
        val tray = createTray()
        assertFalse(tray.putAway(setOf("two"), "study"))
        assertFalse(tray.putAway(setOf("missing")))
        assertEquals(initial, tray.snapshot)
        assertTrue(tray.putAway(setOf("two", "four"), "study"))
        val saved = tray.snapshot
        assertFalse(tray.bringBack(setOf("four"), "study"))
        assertFalse(tray.bringBack(setOf("one")))
        assertEquals(saved, tray.snapshot)
    }

    @Test fun oldLookAndPrivateCannotMoveOrReadThePersonalList() {
        val old = createTray(line = false)
        assertFalse(old.putAway(setOf("one")))
        assertEquals(initial, old.snapshot)
        val privateTray = createTray(privateMode = true)
        assertTrue(privateTray.snapshot.parked.isEmpty())
        assertFalse(privateTray.putAway(privateTray.snapshot.tabs.map { it.id }.toSet()))
        assertFalse(privateTray.bringBack(setOf("one")))
        assertTrue(privateTray.snapshot.recentlyClosed.isEmpty())
    }

    @Test fun closingAGroupRecordsOneTimedEntryWithEveryFieldAndRestoresEveryPosition() {
        val tray = createTray()
        val closed = checkNotNull(tray.closeGroup("study"))
        assertEquals(200L, closed.closedAt)
        assertEquals(listOf(1, 3), closed.positions)
        assertEquals(initial.groups, closed.groups)
        assertEquals(listOf(closed), tray.snapshot.recentlyClosed)
        val reopened = createTray(tray.snapshot)
        assertTrue(reopened.restore(closed))
        assertEquals(initial.tabs, reopened.snapshot.tabs)
        assertEquals(initial.groups, reopened.snapshot.groups)
        assertEquals("two", reopened.snapshot.selected)
        assertTrue(reopened.snapshot.recentlyClosed.isEmpty())
    }

    @Test fun useAndUndoAreSingleWritesAndAnExistingNameDoesNotCreateAnotherGroup() {
        val writes = mutableListOf<TabSnapshot>()
        val tabs = ManualTabs(initial, true, save = { _, next -> writes += next }, now = { 321L })
            .apply { lineLook = { true } }
        val change = checkNotNull(tabs.useGroups(initial, listOf(" sESSions  " to listOf("three", "one"))))
        assertEquals(0, change.created)
        assertEquals(initial.groups.single(), change.reused)
        assertEquals(initial.groups, tabs.snapshot.groups)
        assertTrue(tabs.snapshot.tabs.all { it.groupId == "study" })
        assertEquals(1, writes.size)
        assertTrue(tabs.undoGrouping(change))
        assertEquals(initial.copy(revision = 3), tabs.snapshot)
        assertFalse(tabs.undoGrouping(change))
        assertEquals(2, writes.size)
    }

    @Test fun duplicatesAreOptionalAndUndoRestoresTheChosenTabAndItsPrecisePosition() {
        val before = initial.copy(selected = "three", tabs = initial.tabs.map {
            if (it.id == "three") it.copy(address = "https://one.invalid/page#old", lastTouchedAt = 50) else it
        })
        val model = createTray(before)
        val plan = TabSorting.suggest(before.tabs, false)
        assertEquals(before, model.snapshot)
        val edit = checkNotNull(model.useGroups(before, emptyList(), plan.duplicates))
        assertEquals("one", model.snapshot.selected)
        assertEquals(listOf("one", "two", "four"), model.snapshot.tabs.map { it.id })
        assertTrue(model.undoGrouping(edit))
        assertEquals(before.copy(revision = 3), model.snapshot)
        val current = model.snapshot
        val later = checkNotNull(model.useGroups(current, listOf("New" to listOf("one", "three"))))
        assertEquals(1, later.created)
        assertEquals(200L, model.snapshot.groups.last().madeAt)
        model.rememberTitle("three", "Owner edit")
        assertFalse(model.undoGrouping(later))
        assertEquals("Owner edit", model.snapshot.tabs.first { it.id == "three" }.title)
        assertNull(model.useGroups(current, emptyList(), plan.duplicates))
    }

    @Test fun bulkRestoreHonoursRecencyAndNeverPartiallyReopensAnOverflow() {
        val model = createTray()
        model.close("one")
        model.closeGroup("study")
        val entries = model.snapshot.recentlyClosed
        assertTrue(model.restoreAll(entries))
        assertEquals(initial.tabs, model.snapshot.tabs)
        assertEquals(initial.groups, model.snapshot.groups)
        assertTrue(model.snapshot.recentlyClosed.isEmpty())
        val full = initial.copy(tabs = List(MAX_TABS - 1) { page("active-$it") },
            selected = "active-0", groups = emptyList(), recentlyClosed = entries)
        val almostFull = createTray(full)
        assertFalse(almostFull.restoreAll(entries))
        assertEquals(full, almostFull.snapshot)
    }
}
