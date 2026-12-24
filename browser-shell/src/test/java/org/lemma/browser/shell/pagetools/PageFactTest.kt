// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFactTest {
    private val today = LocalDate.of(2026, 12, 24)
    @Test fun closingDateHasToBeNearbyAndReal() {
        val january = "2027-01-15"
        val cases = listOf(
            "Deadline 15 January" to january,
            "15 Jan 2027: closing date" to january,
            "It closes January 15." to january,
            "Doors close on 15/01/2027" to january,
            "APPLY by 15.01.2027" to january,
            "Last day is 2027-01-15" to january,
            "Due January 15, 2027" to january,
            "Applications accepted until 15 Jan" to january,
            "Deadline: 24 December" to "2026-12-24",
            "Deadline: 23 December" to "2027-12-23",
            "29 February is the last day" to "2028-02-29",
            "Due: 29 February 2027" to null,
            "Due 31 April" to null,
            "Open 15 January" to null,
            "No closing date yet" to null,
            "Deadline 00/01/2027" to null,
            "Deadline 2027-13-01" to null,
            "Deadline 15/01.2027" to null,
            "Open 4 Jan, please apply by 15 Jan" to january,
            "15 Jan deadline. Ceremony on 12 Feb" to january,
            "deadline" + " ".repeat(80) + "15 Jan" to january,
            "deadline" + " ".repeat(81) + "15 Jan" to null,
            "overdue 15 Jan" to null,
        )
        for ((text, expected) in cases) assertEquals(text, expected, PageFact.value(text, "date", null, today))
    }

    @Test fun currencyAndWordKeepTheWholeFact() {
        assertEquals("₹1,240.50", PageFact.value("Seats 4 • ₹1,240.50 or USD 20", "price", null, today))
        assertEquals("20 EUR", PageFact.value("Cost 20 EUR", "price", null, today))
        assertEquals("₹120", PageFact.value("Fee ₹120 per month", "word", "fee", today))
        assertEquals("2027-01-15", PageFact.value("15 January • registration", "word", "registration", today))
        assertEquals("250", PageFact.value("Seats: 250", "word", "seats", today))
        assertNull(PageFact.value("Seatbelts 12", "word", "seat", today))
        assertNull(PageFact.value("250", "price", null, today))
    }

    @Test fun watchMarksThePrintedWordsOfTheWinningFact() {
        val page = "Opens 4 Jan 2027. Apply by 15.01.2027. Orientation 1 February."
        val deadline = checkNotNull(PageFact.find(page, "date", null, today))
        assertEquals("2027-01-15", deadline.value)
        assertEquals("15.01.2027", page.substring(deadline.span))
        val fees = "Seats 20. Fee ₹1,240.50 due now."
        val amount = checkNotNull(PageFact.find(fees, "word", "fee", today))
        assertEquals("₹1,240.50", fees.substring(amount.span))
    }

    @Test fun anythingNewRequiresMoreThanTwoPercentDifferentWords() {
        val original = (1..100).map(Int::toString)
        val first = PageFact.signature(original.joinToString(" "))
        fun changed(count: Int) = PageFact.changed(first, PageFact.signature(
            (original.drop(count) + List(count) { "new" }).joinToString(" ")))
        assertFalse(changed(0))
        assertFalse(changed(2))
        assertTrue(changed(3))
        assertTrue(PageFact.changed(first, PageFact.signature("one word")))
        assertFalse(PageFact.changed(first, PageFact.signature(original.reversed().joinToString(" "))))
    }
}
