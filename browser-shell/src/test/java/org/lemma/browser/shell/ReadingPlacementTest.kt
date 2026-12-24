// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReadingPlacementTest {
    private val group = TabGroup("g", "Admissions", TabGroupColour.GREEN)
    private fun tab(id: String) = ManualTab(id, "https://$id.invalid/", id, 123,
        groupId = group.id.takeUnless { id == "owner" })
    private val original = TabSnapshot(3, listOf("owner", "one", "two", "three").map(::tab),
        "owner", listOf(group))
    private val keep = ReadQuestion(afterwards = "keep")

    private fun tray(hidden: Set<String>) = ManualTabs(original, true, now = { 250L },
        newId = { error("A read must not invent a tab") }).apply {
        lineLook = { true }
        if (hidden.isNotEmpty()) assertTrue(putAway(hidden, group.id.takeIf { hidden.size == 3 }))
    }

    private fun placement(tabs: ManualTabs) = checkNotNull(tabs.snapshot.readingPlacement(group.id))
    private fun targets(atStart: ReadingPlacement) = atStart.members.map {
        ReadingTarget(it.id, checkNotNull(it.address), it.title, true)
    }
    private fun rows(atStart: ReadingPlacement) = targets(atStart).map {
        PageFinding(it, if (it.handle == "two") "unopened" else "found")
    }

    @Test fun closeLeavesTheExactOriginalPersonalListAndAllStoredRows() {
        for (hidden in listOf(emptySet(), setOf("two"), setOf("one", "two", "three"))) {
            val tabs = tray(hidden)
            val before = tabs.snapshot
            val placement = placement(tabs)
            assertEquals(emptySet<String>(), placement.afterwards(tabs, ReadQuestion(), rows(placement)))
            assertSame(before, tabs.snapshot)
        }
    }

    @Test fun leaveNeverTouchesAnAlreadyOpenOriginal() {
        val tabs = tray(emptySet())
        val placement = placement(tabs)
        assertEquals(emptySet<String>(), placement.afterwards(tabs, keep, rows(placement)))
        assertSame(original, tabs.snapshot)
    }

    @Test fun leaveReturnsOnlyStoredMembersInTheirOwnOrderIncludingAnAttemptedUnavailablePage() {
        for (hidden in listOf(setOf("two"), setOf("one", "two", "three"))) {
            val tabs = tray(hidden)
            val before = tabs.snapshot
            val placement = placement(tabs)
            assertEquals(original.tabs.drop(1), placement.members)
            assertEquals(hidden, placement.afterwards(tabs, keep, rows(placement)))
            val after = tabs.snapshot
            assertEquals(before.selected, after.selected)
            assertEquals(original.tabs.map { it.id }, after.tabs.map { it.id })
            assertEquals(original.groups, after.groups)
            assertTrue(after.parked.isEmpty())
            before.tabs.forEach { open -> assertSame(open, after.tabs.single { it.id == open.id }) }
        }
    }

    @Test fun stopDropsTheOnlyTemporarySessionAndNeverReopensAStoredTab() {
        val tabs = tray(setOf("one", "two", "three"))
        val before = tabs.snapshot
        val placement = placement(tabs)
        var opened = 0
        var closed = 0
        val reader = ReadingRun(targets(placement), keep, emptyMap(), LocalDate.of(2027, 1, 1),
            { 1L }, { true }, { true }, { _, _ -> opened++; AutoCloseable { closed++ } }, {}) { rows, _ ->
            if (rows != null) placement.afterwards(tabs, keep, rows)
        }
        assertEquals(0, opened)
        assertTrue(reader.start())
        reader.stop()
        assertEquals(1, opened)
        assertEquals(1, closed)
        assertSame(before, tabs.snapshot)
    }

    @Test fun aSkippedMemberStaysStoredEvenWhenTheOtherTwoReturn() {
        val tabs = tray(setOf("one", "two", "three"))
        val placement = placement(tabs)
        val rows = rows(placement).take(2) + PageFinding(targets(placement).last(), "skipped")
        assertEquals(setOf("one", "two"), placement.afterwards(tabs, keep, rows))
        assertEquals("three", tabs.snapshot.parked.single().value.id)
        assertEquals(listOf("owner", "one", "two"), tabs.snapshot.tabs.map { it.id })
    }

    @Test fun stalePlacementPrivateRowsAndFullTraysAreRefusedWithoutClosingOriginals() {
        val tabs = tray(setOf("two"))
        val snapshot = tabs.snapshot
        val placement = placement(tabs)
        val privatePage = targets(placement)[1].copy(personal = false)
        assertNull(placement.afterwards(tabs, keep, listOf(PageFinding(privatePage, "found"))))
        assertSame(snapshot, tabs.snapshot)
        assertTrue(tabs.bringBack(setOf("two")))
        val after = tabs.snapshot
        assertNull(placement.afterwards(tabs, keep, rows(placement)))
        assertSame(after, tabs.snapshot)
        val full = snapshot.copy(tabs = snapshot.tabs + (1..MAX_TABS - snapshot.tabs.size).map {
            tab("other$it").copy(groupId = null)
        })
        val packed = ManualTabs(full, true).apply { lineLook = { true } }
        val saved = placement(packed)
        assertFalse(saved.fits(keep, targets(saved)))
        assertTrue(saved.fits(ReadQuestion(), targets(saved)))
        assertNull(saved.afterwards(packed, keep, rows(saved)))
        assertSame(full, packed.snapshot)
    }
}
