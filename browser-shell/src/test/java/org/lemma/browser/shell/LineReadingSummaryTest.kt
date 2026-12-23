// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.history.ReadState
import org.lemma.browser.shell.history.ReadingPosition

class LineReadingSummaryTest {
    private val now = Instant.parse("2026-12-23T08:30:00Z").toEpochMilli()
    private fun tab(id: String) = ManualTab(id, "https://reading.invalid/$id", "Title", now)
    private fun position(address: String, percent: Int, words: Int = 1000) =
        ReadingPosition(address, words, percent, now - 10_000, now)

    @Test fun eachReadingLabelUsesTheSameBoundariesAsHistory() {
        val labels = linkedMapOf(
            0 to ReadState.BEGUN, 24 to ReadState.BEGUN,
            25 to ReadState.HALF, 74 to ReadState.HALF,
            75 to ReadState.NEARLY, 89 to ReadState.NEARLY,
            90 to ReadState.READ, 100 to ReadState.READ,
        )
        for ((percent, label) in labels) {
            val row = lineReadingSummary(listOf(tab("page")), false) { position(it, percent) }.rows.getValue("page")
            assertEquals(label, row.progress)
            assertFalse(row.neverScrolled)
        }
    }

    @Test fun onlyAnExplicitUnscrolledObservationCanLabelTheFirstScreen() {
        val tabs = listOf(tab("a"))
        for (scrolled in listOf(null, false, true)) {
            val result = lineReadingSummary(tabs, false, { key ->
                assertEquals(tabs.first().address, key)
                scrolled
            }) { position(it, 18) }
            assertEquals(scrolled == false, result.rows.getValue("a").neverScrolled)
        }
        val missing = lineReadingSummary(tabs, false, { error("No progress") }) { null }
        assertFalse(missing.rows.getValue("a").neverScrolled)
    }

    @Test fun theSavedPositionAloneCanSupplyAnExplicitScrollObservation() {
        for (sawMore in listOf(true, false, null)) {
            val result = lineReadingSummary(listOf(tab("saved")), false) { address ->
                ReadingPosition(address, 1800, 20, now - 2_000, now, sawMore)
            }
            assertEquals(sawMore == false, result.rows.getValue("saved").neverScrolled)
        }
    }

    @Test fun aShortPageThatFitsIsReadEvenWithoutAScroll() {
        for (words in listOf(90, 160)) {
            val summary = lineReadingSummary(listOf(tab("fit")), false) { address ->
                ReadingPosition(address, words, 100, now - 2_000, now, false)
            }
            val row = summary.rows.getValue("fit")
            assertEquals(ReadState.READ, row.progress)
            assertFalse(row.neverScrolled)
            assertNull(summary.totalMinutesLeft)
        }
    }

    @Test fun fullMinutesUseTheWholeArticleAndRemainingMinutesRoundOnlyOnce() {
        val row = lineReadingSummary(listOf(tab("a")), false) { position(it, 50, 401) }.rows.getValue("a")
        assertEquals(3, row.fullMinutes)
        assertEquals(2, row.minutesLeft)
        assertFalse(row.neverScrolled)
        val last = lineReadingSummary(listOf(tab("b")), false) { position(it, 89, 150) }
        assertEquals(1, last.rows.getValue("b").fullMinutes)
        assertEquals(1, last.totalMinutesLeft)
    }

    @Test fun threePagesHaveTwentySixMinutesLeftAndAReadPageStillShowsItsFullMinutes() {
        val tabs = listOf(tab("one"), tab("two"), tab("three"))
        val summary = lineReadingSummary(tabs, false) { address ->
            when (address) {
                tabs[0].address -> position(address, 50, 4_000)
                tabs[1].address -> position(address, 20, 4_000)
                tabs[2].address -> position(address, 90, 4_000)
                else -> error("Unrelated address")
            }
        }
        assertEquals(tabs.map { it.id }, summary.rows.keys.toList())
        assertEquals(26, summary.totalMinutesLeft)
        assertEquals(20, summary.rows.getValue("three").fullMinutes)
        assertNull(summary.rows.getValue("three").minutesLeft)
    }

    @Test fun unfinishedShortPagesAndFinishedPagesDoNotInventMinutesRemaining() {
        for (words in listOf(0, 1, 149)) {
            val summary = lineReadingSummary(listOf(tab("a")), false) { position(it, 60, words) }
            val row = summary.rows.getValue("a")
            assertEquals(ReadState.HALF, row.progress)
            assertNull(row.minutesLeft)
            assertNull(row.fullMinutes)
            assertNull(summary.totalMinutesLeft)
        }
        assertNull(lineReadingSummary(listOf(tab("read")), false) { position(it, 100) }.totalMinutesLeft)
    }

    @Test fun aMissingPositionHasNoEstimateOrClaimAboutScrolling() {
        val pages = listOf(tab("a"), ManualTab("new"), ManualTab("blank", "about:blank"), ManualTab("file", "file:///page"))
        val lookedUp = mutableListOf<String>()
        val summary = lineReadingSummary(pages, false) { address -> lookedUp.add(address); null }
        assertEquals(listOf(pages.first().address), lookedUp)
        assertEquals(4, summary.rows.size)
        assertTrue(summary.rows.values.all { it == LineReadingStatus(null, ReadState.NOT_OPENED, false, null) })
        assertNull(summary.totalMinutesLeft)
    }

    @Test fun aHistoryDeletionRemovesTheEstimateAtTheNextSnapshot() {
        val pages = listOf(tab("one"), tab("one"), tab("two").copy(address = tab("one").address))
        val before = lineReadingSummary(pages, false) { position(it, 80) }
        assertEquals(listOf("one", "two"), before.rows.keys.toList())
        assertEquals(2, before.totalMinutesLeft)
        val after = lineReadingSummary(pages, false) { null }
        assertNull(after.totalMinutesLeft)
        assertTrue(after.rows.values.all { it.progress == ReadState.NOT_OPENED })
    }

    @Test fun privateWindowsNeverLookUpTheAddressOrExposePersonalLabels() {
        val hidden = lineReadingSummary(listOf(tab("a")), true, { error("Private page") }) {
            error("Private pages cannot consult history")
        }
        assertEquals(LineReadingSummary(null, emptyMap()), hidden)
        assertEquals(hidden, lineReadingSummary(emptyList(), false) { error("No tab") })
    }
}
