// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewTabRowsTest {
    @Test fun continuePrioritizesReadingListAndStopsAfterThreeAvailableRows() {
        val opened = mutableListOf<String>()
        var afterLimit = 0
        val readingList = NewTabRow("Reading list", "2 unread items") { opened.add("reading") }
        val rows = continueRows(false, { readingList }, listOf(
            NewTabRowProvider { null },
            NewTabRowProvider { throw IllegalStateException("Host unavailable") },
            NewTabRowProvider { NewTabRow("Research") { opened.add("research") } },
            NewTabRowProvider { NewTabRow("Drive task") { opened.add("drive") } },
            NewTabRowProvider { afterLimit++; NewTabRow("After limit") {} },
        ))
        assertEquals(listOf("Reading list", "Research", "Drive task"), rows.map { it.title })
        assertEquals(0, afterLimit)
        assertEquals("2 unread items", rows.first().subtitle)
        rows.forEach { it.open() }
        assertEquals(listOf("reading", "research", "drive"), opened)
    }

    @Test fun continueIsEmptyWithoutRowsAndPrivateNeverInvokesProviders() {
        val unavailable = listOf(NewTabRowProvider { null })
        assertTrue(continueRows(false, { null }, unavailable).isEmpty())

        var calls = 0
        val rows = continueRows(true, { calls++; NewTabRow("Reading list") {} }, listOf(
            NewTabRowProvider { calls++; NewTabRow("Research") {} },
        ))
        assertTrue(rows.isEmpty())
        assertEquals(0, calls)
    }
}
