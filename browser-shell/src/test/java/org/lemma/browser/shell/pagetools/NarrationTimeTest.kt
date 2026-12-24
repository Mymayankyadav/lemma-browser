// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NarrationTimeTest {
    @Test fun usesOneHundredAndSixtyWordsPerMinuteAtTheChosenSpeed() {
        val time = NarrationTime(intArrayOf(160))
        assertEquals(60, time.secondsLeft(0, 0.0, 1f))
        assertEquals(30, time.secondsLeft(0, 0.0, 2f))
        assertEquals(80, time.secondsLeft(0, 0.0, .8f))
    }

    @Test fun theRemainderRoundsUpInTenSecondSteps() {
        assertEquals(10, NarrationTime(intArrayOf(1)).secondsLeft(0, 0.0, 1f))
        assertEquals(10, NarrationTime(intArrayOf(26)).secondsLeft(0, 0.0, 1f))
        assertEquals(20, NarrationTime(intArrayOf(27)).secondsLeft(0, 0.0, 1f))
        assertEquals(0, NarrationTime(intArrayOf(0)).secondsLeft(0, 0.0, 1f))
    }

    @Test fun completedSentencesAndTheReadPartOfThisSentenceDoNotCount() {
        val time = NarrationTime(intArrayOf(160, 160, 80))
        assertEquals(90, time.secondsLeft(1, 0.0, 1f))
        assertEquals(60, time.secondsLeft(1, .5, 1f))
        assertEquals(30, time.secondsLeft(1, 1.0, 1f))
        assertEquals(0, time.secondsLeft(3, 0.0, 1f))
    }

    @Test fun seekingBackRestoresTheEarlierEstimate() {
        val time = NarrationTime(intArrayOf(160, 160))
        assertEquals(30, time.secondsLeft(1, .5, 1f))
        assertEquals(120, time.secondsLeft(0, 0.0, 1f))
    }

    @Test fun emptyTextAndOutOfRangeProgressCannotMakeNegativeTime() {
        assertEquals(0, NarrationTime(intArrayOf()).secondsLeft(0, 0.0, 1f))
        assertEquals(0, NarrationTime(intArrayOf()).secondsLeft(-1, 0.0, 1f))
        val time = NarrationTime(intArrayOf(160))
        assertEquals(60, time.secondsLeft(-1, -3.0, 1f))
        assertEquals(0, time.secondsLeft(0, 9.0, 1f))
        assertEquals(60, time.secondsLeft(0, Double.NaN, 1f))
    }

    @Test fun unknownOrUnrepresentableSpeedHasNoEstimate() {
        val time = NarrationTime(intArrayOf(160))
        listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.MIN_VALUE).forEach {
            assertNull(time.secondsLeft(0, 0.0, it))
        }
    }

    @Test fun totalsDoNotOverflowAtLargeWordCounts() {
        val time = NarrationTime(intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(1610612740, time.secondsLeft(0, 0.0, 1f))
        assertEquals(805306370, time.secondsLeft(1, 0.0, 1f))
    }

    @Test fun punctuationDoesNotAddWordsAndSentenceOffsetsStayInTheArticle() {
        val text = "One, two. Three!"
        val time = NarrationTime.from(text, speechSentences(text, Locale.ENGLISH), Locale.ENGLISH)
        assertEquals(10, time.secondsLeft(0, 0.0, 1f))
        assertEquals(0, time.secondsLeft(2, 0.0, 1f))
        val punctuation = "… — !"
        assertEquals(0, NarrationTime.from(punctuation, speechSentences(punctuation, Locale.ENGLISH), Locale.ENGLISH)
            .secondsLeft(0, 0.0, 1f))
    }

    @Test fun supplementaryLettersAreWordsButPunctuationAndEmojiAreNot() {
        val text = List(27) { "\uD835\uDC00" }.joinToString(" ")
        assertEquals(20, NarrationTime.from(text, speechSentences(text, Locale.ENGLISH), Locale.ENGLISH)
            .secondsLeft(0, 0.0, 1f))
        val emoji = "\uD83C\uDF31 …"
        assertEquals(0, NarrationTime.from(emoji, speechSentences(emoji, Locale.ENGLISH), Locale.ENGLISH)
            .secondsLeft(0, 0.0, 1f))
    }
}
