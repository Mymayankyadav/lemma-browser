// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.pagetools.ReadingProgress
import org.lemma.browser.shell.pagetools.mayReadProgress
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

class ReadingFactsTest {
    private val zone = ZoneId.of("UTC")

    @Test fun progressRequiresTheMatchingSuccessfulPersonalVisit() {
        assertTrue(mayReadProgress(false, false, true, true))
        assertFalse(mayReadProgress(true, false, true, true))
        assertFalse(mayReadProgress(false, true, true, true))
        assertFalse(mayReadProgress(true, true, true, true))
        assertFalse(mayReadProgress(false, false, false, true))
        assertFalse(mayReadProgress(false, false, true, false))
    }

    @Test fun readingBoundariesAndWholeMinutes() {
        assertNull(minutesLeft(149, 0))
        assertEquals(1, minutesLeft(150, 0))
        assertEquals(1, minutesLeft(200, 0))
        assertEquals(2, minutesLeft(201, 0))
        assertEquals(2, minutesLeft(800, 50))
        assertEquals(1, minutesLeft(800, 100))
        assertEquals(listOf(ReadState.NOT_OPENED, ReadState.BEGUN, ReadState.HALF, ReadState.HALF,
            ReadState.NEARLY, ReadState.NEARLY, ReadState.READ, ReadState.READ),
            listOf(null, 24, 25, 74, 75, 89, 90, 100).map(::readState))
    }

    @Test fun wordsStartWithTheTypedLetters() {
        assertEquals(3, ReadingProgress.mentionsIn("art, Article, part, ARTISTIC", "art"))
        assertEquals(2, ReadingProgress.mentionsIn("été, Étendue, tête", "ét"))
        assertEquals(0, ReadingProgress.mentionsIn("art", ""))
    }

    @Test fun calendarUsesLocalMonthAndAlwaysExcludesNextMidnight() {
        val jan3 = Instant.parse("2027-01-03T23:59:59Z")
        val previous = visitMonth(jan3, zone)
        assertEquals(YearMonth.of(2026, 12), previous.month)
        assertEquals(Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(), previous.start)
        assertEquals(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), previous.endExclusive)
        assertEquals(YearMonth.of(2027, 1), visitMonth(jan3.plusSeconds(1), zone).month)
        assertEquals(YearMonth.of(2027, 1), visitMonth(jan3, ZoneId.of("Asia/Kolkata")).month)
    }

    @Test fun frequentSitesCombineVisitsAndExcludeExistingPlaces() {
        fun row(host: String, path: String, n: Long) = HistoryAddressVisits("https://$host.example/$path", n, 1L)
        val rows = listOf(row("held", "a", 99), row("few", "d", 2), row("book", "a", 2),
            row("www.book", "b", 1), row("blog", "b", 7), row("news", "e", 5))
        val places = setOf("https://www.held.example/pinned")
        assertEquals(listOf("blog.example", "news.example", "book.example"), oftenVisited(rows, places).map { it.site })
        assertEquals(3L, oftenVisited(rows, places).last().visits)
        assertEquals(3, oftenVisited(rows + row("another", "x", 10), places).size)
    }

    @Test fun onlyTwoReadPagesOnTheSameSiteYieldACount() {
        fun row(site: String, n: Int, month: String) = ReadingPosition("https://$site.example/$n", 400, n,
            Instant.parse(month + "-05T00:00:00Z").toEpochMilli(), 1800000000000L)
        val subset = listOf(row("book", 89, "2026-01"), row("book", 90, "2026-11"), row("else", 98, "2026-10"))
        assertNull(siteReadCount(subset, "book.example", zone))
        assertEquals(SiteReadCount(2, YearMonth.of(2026, 9)),
            siteReadCount(subset + row("book", 100, "2026-09"), "book.example", zone))
    }
}
