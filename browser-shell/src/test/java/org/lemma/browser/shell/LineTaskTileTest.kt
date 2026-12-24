// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test

class LineTaskTileTest {
    @Test fun oneTaskIsAlwaysImmediatelyAfterTheSelectedOwnerPage() {
        val rows = listOf(
            LinePageRows.Row(null, listOf("first"), false),
            LinePageRows.Row("g", listOf("two", "three"), true),
            LinePageRows.Row(null, listOf("last"), false),
        )
        for (width in 1..2) {
            val cards = rows.withTask("two", width)
            assertEquals(listOf("first", "two", TASK_SLOT, "three", "last"), cards.flatMap { it.refs })
            assertEquals("g", cards.single { TASK_SLOT in it.refs }.group)
            assertTrue(cards.all { it.refs.size <= width })
            assertEquals(rows, rows.withTask(null, width))
            assertEquals(rows, rows.withTask("missing", width))
        }
    }
}
