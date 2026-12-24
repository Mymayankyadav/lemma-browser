// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabTimeLabelsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(value: String, inZone: ZoneId = zone): Long =
        LocalDateTime.parse(value).atZone(inZone).toInstant().toEpochMilli()

    @Test fun groupAgeHasEachCalendarWordingAndExactBoundaries() {
        val now = at("2026-12-23T09:00")
        val cases = listOf(
            "2026-12-23T08:00" to TabGroupAgeKind.TODAY,
            "2026-12-22T23:59" to TabGroupAgeKind.YESTERDAY,
            "2026-12-17T09:00" to TabGroupAgeKind.WEEKDAY,
            "2026-12-16T09:00" to TabGroupAgeKind.DATE,
            "2026-10-25T09:00" to TabGroupAgeKind.DATE,
            "2026-10-24T09:00" to TabGroupAgeKind.MONTH,
        )
        for ((date, kind) in cases) {
            val result = TabTimeLabels.groupAge(at(date), now, zone)!!
            assertEquals(date, kind, result.kind)
            assertEquals(date.substringBefore('T'), result.date.toString())
        }
    }

    @Test fun oldAndFutureGroupsHaveNoInventedDate() {
        val now = at("2026-12-23T09:00")
        assertNull(TabTimeLabels.groupAge(null, now, zone))
        assertNull(TabTimeLabels.groupAge(now + 1, now, zone))
    }

    @Test fun groupAgeUsesLocalMidnightAcrossTheShortDay() {
        val newYork = ZoneId.of("America/New_York")
        val before = at("2026-03-08T00:30", newYork)
        val now = at("2026-03-09T00:30", newYork)
        assertEquals(23 * 60 * 60 * 1000L, now - before)
        assertEquals(TabGroupAgeKind.YESTERDAY, TabTimeLabels.groupAge(before, now, newYork)!!.kind)
    }

    @Test fun nineOClockOffersTodayAndFreezesAtTheDisplayedInstant() {
        val now = at("2026-12-23T09:00")
        val morning = at("2026-12-23T08:30")
        val yesterday = at("2026-12-22T15:00")
        val window = TabTimeLabels.restoreWindow(listOf(null, yesterday, morning, now), now, zone)!!
        assertEquals(ClosedTabsWindowKind.TODAY, window.kind)
        assertEquals(at("2026-12-23T00:00"), window.fromInclusive)
        assertEquals(now + 1, window.untilExclusive)
        assertTrue(window.contains(morning))
        assertTrue(window.contains(now))
        assertFalse(window.contains(now + 1))
        assertFalse(window.contains(yesterday))
        assertFalse(window.contains(null))
    }

    @Test fun threeOClockOffersOnlyThisMorning() {
        val now = at("2026-12-23T15:00")
        val morning = at("2026-12-23T09:00")
        val noon = at("2026-12-23T12:00")
        val afternoon = at("2026-12-23T14:00")
        val window = TabTimeLabels.restoreWindow(listOf(morning, noon, afternoon), now, zone)!!
        assertEquals(ClosedTabsWindowKind.THIS_MORNING, window.kind)
        assertTrue(window.contains(morning))
        assertFalse(window.contains(noon))
        assertFalse(window.contains(afternoon))
        assertEquals(noon, window.untilExclusive)
        assertEquals(window, TabTimeLabels.restoreWindow(listOf(morning), noon, zone))
    }

    @Test fun onlyYesterdayIsOfferedWhenNothingClosedToday() {
        val yesterday = at("2026-12-22T20:00")
        val old = at("2026-12-21T20:00")
        for (hour in listOf("09", "15")) {
            val now = at("2026-12-23T$hour:00")
            val window = TabTimeLabels.restoreWindow(listOf(yesterday, old, null), now, zone)!!
            assertEquals(ClosedTabsWindowKind.YESTERDAY, window.kind)
            assertTrue(window.contains(yesterday))
            assertFalse(window.contains(old))
            assertFalse(window.contains(at("2026-12-23T00:00")))
        }
    }

    @Test fun afternoonOnlyDoesNotOfferYesterdayOrAnEmptyMorning() {
        val now = at("2026-12-23T15:00")
        assertNull(TabTimeLabels.restoreWindow(listOf(at("2026-12-23T14:00"), at("2026-12-22T09:00")), now, zone))
        assertNull(TabTimeLabels.restoreWindow(listOf(at("2026-12-21T09:00"), null), now, zone))
        assertNull(TabTimeLabels.restoreWindow(emptyList(), now, zone))
    }

    @Test fun futureRecordsDoNotCreateACurrentPeriod() {
        val now = at("2026-12-23T09:00")
        assertNull(TabTimeLabels.restoreWindow(listOf(now + 1), now, zone))
        val window = TabTimeLabels.restoreWindow(listOf(at("2026-12-22T08:00"), now + 1), now, zone)!!
        assertEquals(ClosedTabsWindowKind.YESTERDAY, window.kind)
    }

    @Test fun yesterdaySpansTheRealShortAndLongLocalDays() {
        val newYork = ZoneId.of("America/New_York")
        for ((now, closed, hours) in listOf(
            Triple("2026-03-09T09:00", "2026-03-08T09:00", 23L),
            Triple("2026-11-02T09:00", "2026-11-01T09:00", 25L),
        )) {
            val window = TabTimeLabels.restoreWindow(listOf(at(closed, newYork)), at(now, newYork), newYork)!!
            assertEquals(ClosedTabsWindowKind.YESTERDAY, window.kind)
            assertEquals(hours * 60 * 60 * 1000, window.untilExclusive - window.fromInclusive)
        }
    }
}
