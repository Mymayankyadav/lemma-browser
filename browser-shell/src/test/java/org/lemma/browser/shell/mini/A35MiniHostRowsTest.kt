// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A35 · the host's rows in the kit's v12 mini menu: order, greyed rows, and closed-before-run. */
class A35MiniHostRowsTest {
    @Test fun hostRowsKeepTheirOrderLabelsAndEnabledState() {
        val items = miniHostItems(listOf(
            MiniHostRow("Send to Lemma") {},
            MiniHostRow("Start Watch", enabled = false) {},
            MiniHostRow("Ask about selection") {},
        ))
        assertEquals(listOf("Send to Lemma", "Start Watch", "Ask about selection"), items.map { it.label.toString() })
        assertEquals(listOf(true, false, true), items.map { it.enabled })
        assertTrue(miniHostItems(emptyList()).isEmpty())
    }

    @Test fun aTapReportsTheMenuClosedOnceAndThenRunsTheRow() {
        val events = mutableListOf<String>()
        val report = MiniMenuShownReport { events += "shown=$it" }
        val item = miniHostItems(listOf(MiniHostRow("Send to Lemma") { events += "run" })).single()
        report.opened()
        report.opened()
        chooseHostItem(item, report) { true }
        // The dialog's own dismiss listener arrives later; it must not report a second close.
        report.closed()
        assertEquals(listOf("shown=true", "shown=false", "run"), events)
    }

    @Test fun aGreyedOrUnusableRowClosesTheMenuWithoutRunning() {
        val events = mutableListOf<String>()
        val report = MiniMenuShownReport { events += "shown=$it" }
        val greyed = miniHostItems(listOf(MiniHostRow("Start Watch", enabled = false) { events += "greyed" })).single()
        val usable = miniHostItems(listOf(MiniHostRow("Send to Lemma") { events += "unusable" })).single()
        report.opened()
        chooseHostItem(greyed, report) { true }
        report.opened()
        chooseHostItem(usable, report) { false }
        assertEquals(listOf("shown=true", "shown=false", "shown=true", "shown=false"), events)
        assertFalse(events.any { it == "greyed" || it == "unusable" })
    }

    @Test fun closingWithoutOpeningReportsNothing() {
        val events = mutableListOf<Boolean>()
        MiniMenuShownReport { events += it }.closed()
        assertTrue(events.isEmpty())
    }
}
