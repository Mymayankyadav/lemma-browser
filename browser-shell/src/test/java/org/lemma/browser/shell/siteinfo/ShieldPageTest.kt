// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mozilla.geckoview.ContentBlocking

class ShieldPageTest {
    @Test fun pageAndDailyTotalsOnlyRememberDayAndKind() {
        val remembered = mutableListOf<Pair<Long, String>>()
        var batches = 0
        val page = PageCounts { entries ->
            batches++
            assertEquals(3, entries.size)
            for (entry in entries) repeat(entry.number.toInt()) { remembered.add(entry.day to entry.kind) }
        }
        val advert = ContentBlocking.AntiTracking.AD
        val tracker = ContentBlocking.AntiTracking.ANALYTIC
        repeat(3) { page.kept(keptOutKind(tracker), 5L) }
        assertEquals(3, page.total)
        page.kept(keptOutKind(advert or tracker), 6L)
        page.kept(KeptOut.COOKIE, 6L)
        assertEquals(5, page.total)
        assertEquals(3, page[KeptOut.TRACKER])
        assertEquals(1, page[KeptOut.ADVERT])
        assertEquals(1, page[KeptOut.COOKIE])
        assertEquals(0, batches)
        assertEquals(3L, page.awaitingWrite(5L..5L))
        page.flush()
        assertEquals(5, page.total)
        assertEquals(0L, page.awaitingWrite(5L..6L))
        page.clear()
        assertEquals(1, batches)
        assertEquals(0, page.total)
        assertEquals(List(3) { 5L to "TRACKER" } + listOf(6L to "ADVERT", 6L to "COOKIE"), remembered)
    }

    @Test fun noWriterForPrivatePagesAndWeekStartsOnLocalCalendarDay() {
        val page = PageCounts(null)
        page.kept(KeptOut.ADVERT, 9)
        assertEquals(1, page.total)
        assertEquals(0L, page.awaitingWrite(0L..10L))
        page.clear()
        assertEquals(0, page.total)
        val sunday = LocalDate.of(2027, 1, 3)
        val today = sunday.toEpochDay()
        assertEquals((today - 6)..today, currentWeek(sunday, Locale.UK))
        assertEquals(today..today, currentWeek(sunday, Locale.US))
    }
}
