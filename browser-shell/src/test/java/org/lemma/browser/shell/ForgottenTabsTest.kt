// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgottenTabsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun day(value: Long) = value * DAY_MILLIS
    private fun tab(id: String, touched: Long = 0) = ManualTab(id, "https://$id.example/", id, touched)

    @Test fun twentyDaysShowNothingTwentyOneStartsTheRowAndFourteenMoreMakesItDue() {
        val tabs = listOf(tab("a"), tab("b"))
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(tabs, false, day(20), rowShown = true, zone = zone))
        val first = ForgottenTabs.evaluate(tabs, false, day(21), rowShown = true, zone = zone)
        assertEquals(listOf("a", "b"), first.ids)
        assertEquals(day(21), first.forgottenSince)
        assertEquals(day(35), first.putAwayAt)
        assertTrue(first.dueIds.isEmpty())
        val before = ForgottenTabs.evaluate(tabs, false, day(35) - 1, forgottenSince = first.forgottenSince, rowShown = true, zone = zone)
        assertTrue(before.dueIds.isEmpty())
        val due = ForgottenTabs.evaluate(tabs, false, day(35), forgottenSince = first.forgottenSince, zone = zone)
        assertEquals(listOf("a", "b"), due.dueIds)
        assertEquals(day(21), due.forgottenSince)
        assertEquals(day(35), due.putAwayAt)
    }

    @Test fun merelyComputingEligibilityDoesNotStartAnUnseenReminder() {
        val result = ForgottenTabs.evaluate(listOf(tab("a")), false, day(80), zone = zone)
        assertEquals(listOf("a"), result.ids)
        assertNull(result.forgottenSince)
        assertNull(result.putAwayAt)
        assertTrue(result.dueIds.isEmpty())
    }

    @Test fun pinnedSoundingTaskPrivateSelectedAndPutAwayPagesNeverCount() {
        val tabs = listOf(
            tab("a"), tab("pinned").copy(pinned = true), tab("sound"), tab("task"),
            tab("selected"), tab("away"), tab("new", day(39)), tab("future", day(50)),
        )
        val result = ForgottenTabs.evaluate(tabs, false, day(40), forgottenSince = day(21),
            soundingIds = setOf("sound"), taskIds = setOf("task"), excludedIds = setOf("selected", "away"), zone = zone)
        assertEquals(listOf("a"), result.ids)
        assertEquals(listOf("a"), result.dueIds)
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(tabs, true, day(40), forgottenSince = day(21), rowShown = true, zone = zone))
    }

    @Test fun keepOpenResetsTheReminderAndStartsInactivityAgain() {
        val old = listOf(tab("a"))
        val shown = ForgottenTabs.evaluate(old, false, day(21), rowShown = true, zone = zone)
        val kept = old.map { it.copy(lastTouchedAt = day(25)) }
        val afterKeep = ForgottenTabs.evaluate(kept, false, day(25), forgottenSince = shown.forgottenSince, rowShown = true, zone = zone)
        assertEquals(ForgottenTabsState(), afterKeep)
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(kept, false, day(45), rowShown = true, zone = zone))
        val again = ForgottenTabs.evaluate(kept, false, day(46), rowShown = true, zone = zone)
        assertEquals(day(46), again.forgottenSince)
        assertEquals(day(60), again.putAwayAt)
        assertTrue(again.dueIds.isEmpty())
    }

    @Test fun anOwnersChosenAgeAndNeverArePreserved() {
        val tabs = listOf(tab("a"))
        assertEquals(listOf("a"), ForgottenTabs.evaluate(tabs, false, day(7), inactiveDays = 7, zone = zone).ids)
        assertEquals(listOf("a"), ForgottenTabs.evaluate(tabs, false, day(14), inactiveDays = 14, zone = zone).ids)
        assertTrue(ForgottenTabs.evaluate(tabs, false, day(29), inactiveDays = 30, zone = zone).ids.isEmpty())
        assertEquals(listOf("a"), ForgottenTabs.evaluate(tabs, false, day(30), inactiveDays = 30, zone = zone).ids)
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(tabs, false, day(80), inactiveDays = null, forgottenSince = day(21), rowShown = true, zone = zone))
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(tabs, false, day(80), inactiveDays = 0, rowShown = true, zone = zone))
    }

    @Test fun anEmptyOrProtectedSetClearsTheReminderWithoutChangingTheTabs() {
        val tabs = listOf(tab("a").copy(pinned = true))
        val before = tabs.map { it.copy() }
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(tabs, false, day(40), forgottenSince = day(21), zone = zone))
        assertEquals(ForgottenTabsState(), ForgottenTabs.evaluate(emptyList(), false, day(40), forgottenSince = day(21), zone = zone))
        assertEquals(before, tabs)
    }

    @Test fun clockMovingBackDoesNotBringTheDueDateForward() {
        val result = ForgottenTabs.evaluate(listOf(tab("a")), false, day(30), forgottenSince = day(35), rowShown = true, zone = zone)
        assertEquals(day(35), result.forgottenSince)
        assertEquals(day(49), result.putAwayAt)
        assertTrue(result.dueIds.isEmpty())
    }

    @Test fun fourteenCalendarDaysKeepTheDisplayedTimeAcrossDaylightSaving() {
        val newYork = ZoneId.of("America/New_York")
        fun at(value: String) = LocalDateTime.parse(value).atZone(newYork).toInstant().toEpochMilli()
        val shownAt = at("2026-03-01T09:00")
        val dueAt = at("2026-03-15T09:00")
        val result = ForgottenTabs.evaluate(listOf(tab("a", at("2026-01-01T09:00"))), false, shownAt,
            rowShown = true, zone = newYork)
        assertEquals(dueAt, result.putAwayAt)
        assertEquals(day(14) - 60 * 60 * 1000L, dueAt - shownAt)
    }
}
