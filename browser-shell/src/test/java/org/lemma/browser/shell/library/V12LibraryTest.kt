// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import org.junit.Assert.assertEquals
import org.junit.Test

/** B43 VP04: which rows open and close a v12 card (frame native-history: a card per day, the heading inside). */
class V12LibraryTest {
    private fun item(title: String) = LibraryRow.Item(title, "example.org")

    @Test
    fun aHeadingOpensItsCardAndTheLastItemClosesIt() {
        val rows = listOf(
            LibraryRow.Heading("Today"), item("a"), item("b"),
            LibraryRow.Heading("Yesterday"), item("c"),
        )
        assertEquals(listOf(true to false, false to false, false to true, true to false, false to true),
            rows.indices.map { V12Library.edges(rows, it) })
    }

    @Test
    fun rowsWithoutAHeadingMakeOneCardAndAHeadingAloneIsAWholeCard() {
        val rows = listOf(item("a"), item("b"), LibraryRow.Heading("Empty folder"), LibraryRow.Message("Nothing here"))
        assertEquals(true to false, V12Library.edges(rows, 0))
        assertEquals(false to true, V12Library.edges(rows, 1))
        assertEquals(true to true, V12Library.edges(rows, 2))
        assertEquals(true to true, V12Library.edges(listOf(item("only")), 0))
    }
}
