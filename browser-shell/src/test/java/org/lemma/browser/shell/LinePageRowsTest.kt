// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test

class LinePageRowsTest {
    private var now = 0L
    private val layout = LinePageRows { now }
    private fun page(id: Int, group: String? = null) = LinePageRows.Item(id.toString(), group)

    @Test fun tenConsecutiveRightCrossesKeepTheSameTarget() {
        val pages = MutableList(10) { page(it) }
        val order = mutableListOf<String>()
        repeat(10) {
            val row = layout.render(pages, 2).first()
            assertTrue(row.tall)
            order.add(row.refs.last())
            pages.removeAll { it.ref == order.last() }
            now += 50
        }
        assertEquals(listOf("1", "0", "3", "2", "5", "4", "7", "6", "9", "8"), order)
        assertTrue(layout.render(pages, 2).isEmpty())
    }

    @Test fun aGrowingTileRejectsOnlyOpeningForHalfASecond() {
        val all = listOf(page(1), page(2), page(3))
        assertFalse(layout.render(all, 2).last().tall)
        val remaining = listOf(page(2), page(3))
        val rows = layout.render(remaining, 2)
        assertTrue(rows.first().tall)
        assertEquals(listOf("2"), rows.first().refs)
        assertFalse(layout.mayOpen("2"))
        assertTrue(layout.mayOpen("3"))
        now = 499
        assertEquals(rows, layout.render(remaining.reversed(), 2))
        assertFalse(layout.mayOpen("2"))
        now++
        assertTrue(layout.mayOpen("2"))
        layout.reset()
        assertEquals(listOf("2", "3"), layout.render(remaining, 2).single().refs)
    }

    @Test fun groupsKeepTheirOwnRowsUntilTheirLastPageGoesThenUndoRestoresItsSlot() {
        val all = listOf(page(1), page(2, "g"), page(3), page(4, "g"), page(5, "g"))
        val rows = layout.render(all, 2)
        assertEquals(listOf(listOf("1"), listOf("2", "4"), listOf("5"), listOf("3")), rows.map { it.refs })
        assertTrue(layout.render(all.filter { it.group == null }, 2).none { it.group != null })
        assertEquals(rows, layout.render(all, 2))
        assertTrue(layout.render(all, 1).all { it.refs.size == 1 })
    }

    @Test fun selectionLeadsAndRecentUseOrdersTheRest() {
        val snapshot = TabSnapshot(1, listOf(ManualTab("a", lastTouchedAt = 1), ManualTab("b", lastTouchedAt = 5),
            ManualTab("c", lastTouchedAt = 10)), "a")
        assertEquals(listOf("a", "c", "b"), lineTabOrder(snapshot).map { it.id })
    }

    @Test fun storedAliasesOccupyTheirPaletteSlotWithoutChangingThem() {
        val groups = mutableListOf<TabGroup>()
        assertEquals(TabGroupColour.TEAL, nextLineGroupColour(groups))
        groups += TabGroup("1", "first", TabGroupColour.GREY)
        assertEquals(TabGroupColour.ORANGE, nextLineGroupColour(groups))
        groups += TabGroup("2", "second", TabGroupColour.ORANGE)
        assertEquals(TabGroupColour.PURPLE, nextLineGroupColour(groups))
        groups += TabGroup("3", "third", TabGroupColour.PINK)
        assertEquals(TabGroupColour.BLUE, nextLineGroupColour(groups))
        assertEquals(TabGroupColour.GREY, groups.first().colour)
    }
}
