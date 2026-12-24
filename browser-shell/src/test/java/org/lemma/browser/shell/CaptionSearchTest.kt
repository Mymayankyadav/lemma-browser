// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.shell.media.CaptionMoment
import org.lemma.browser.shell.media.CaptionSearch

class CaptionSearchTest {
    @Test fun findsTheDisplayedSentenceWithoutRoundingItsTime() {
        val first = CaptionMoment(.25, "First sentence")
        val second = CaptionMoment(2.75, "Second sentence")
        val search = checkNotNull(CaptionSearch.read(3.0, listOf(first, second)))
        assertEquals(listOf(second), search.matching("  SECOND "))
        assertEquals(listOf(first, second), search.matching("sentence"))
        assertEquals(listOf(first, second), search.matching(""))
        assertEquals(emptyList<CaptionMoment>(), search.matching(".*"))
    }

    @Test fun noTranscriptOrUsefulTimeMeansNoSearch() {
        val cue = CaptionMoment(1.5, "Listen")
        assertNull(CaptionSearch.read(Double.NaN, listOf(cue)))
        assertNull(CaptionSearch.read(2.0, emptyList()))
        assertNull(CaptionSearch.read(2.0, listOf(cue.copy(seconds = -1.0), cue.copy(seconds = 2.1),
            cue.copy(seconds = Double.NaN), cue.copy(sentence = "\n\u202e"))))
        assertNull(CaptionSearch.read(2.0, List(1001) { cue }))
        assertNull(CaptionSearch.read(2.0, List(40) { cue.copy(sentence = "A".repeat(1000)) }))
    }
}
