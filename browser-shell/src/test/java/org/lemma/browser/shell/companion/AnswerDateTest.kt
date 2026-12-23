// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerDateTest {
    private val today = LocalDate.of(2027, 1, 9)

    @Test fun oneDateWithOnlyTheSentenceForTheTask() {
        val sentence = "Send the form by 10 January."
        assertEquals(AnswerDate(today.plusDays(1), sentence),
            AnswerDate.find("Bring your documents. $sentence Ask at the desk.", today))
        listOf(
            "Send it tomorrow.", "Submit on the 10th!", "Apply by 10th of January.",
            "Sunday, January 10, 2027.", "Receive it on 2027-01-10.",
            "10 Jan. 2027", "January 10th.", "It's on 10 JANUARY 2027.",
            "10 January is the deadline. January 10 is also the last day to pay.",
            "Details at https://example.org/dates/2027-02-01. Due by the 10th."
        ).forEach { text ->
            val found = AnswerDate.find(text, today)
            assertEquals(text, today.plusDays(1), found?.day)
            assertEquals(text, "the 10th", found?.words(today))
        }
    }

    @Test fun pastInvalidUnspecifiedOrOutOfRangeDoesNotOfferAReminder() {
        listOf(
            "", "The page has more details.", "Order 10 copies.", "Around March.",
            "In 2028.", "Next Tuesday.", "Yesterday.", "Today.", "The 9th.",
            "By the 3rd.", "January 1.", "December 14, 2026.", "January 10, 2028.",
            "2027-02-29", "Submit on 2027-14-10.", "31 April", "January 11st",
            "02/03/2027", "https://example.org/in/2027-02-01?s=true",
            "The 10th of February 2025.", "Monday, January 10, 2027."
        ).forEach { assertNull(it, AnswerDate.find(it, today)) }
    }

    @Test fun twoDaysOrARangeCannotChooseOneDayForThePerson() {
        listOf(
            "Pay on February 10 or March 2.", "Yesterday or tomorrow.",
            "From 12 to 15 February.", "February 12–15", "10th or 11th of January",
            "January 8 was the old day. January 10 is the new one.",
            "January 10, 2027 or January 10, 2028.", "Tomorrow and the 12th.",
            "January 10, 2027 or 12/02/2027."
        ).forEach { assertNull(it, AnswerDate.find(it, today)) }
    }

    @Test fun boundsAndMonthWordsUseLocalCalendarDays() {
        assertEquals("9 January", AnswerDate.find("9 January 2028.", today)?.words(today))
        assertEquals("10 February", AnswerDate.find("On Feb 10th.", today)?.words(today))
        val end = LocalDate.of(2027, 12, 31)
        assertEquals("1 January", AnswerDate.find("Tomorrow.", end)?.words(end))
        assertEquals("29 February", AnswerDate.find("On 29 February 2028.", end)?.words(end))
        assertNull(AnswerDate.find("On January 1.", end))
        for (ordinal in listOf("1st", "2nd", "3rd", "11th", "12th", "13th", "21st", "22nd", "23rd", "31st")) {
            val before = today.withDayOfMonth(1).minusDays(1)
            val found = AnswerDate.find("January $ordinal, 2027.", before)
            assertEquals("the $ordinal", found?.words(today))
        }
    }
}
