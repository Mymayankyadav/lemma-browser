// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class NarrationVoicesTest {
    private fun voice(id: String, locale: Locale = Locale.US, network: Boolean = false,
        installed: Boolean = true, quality: Int = 200) = NarrationVoiceOption(id, locale, network, installed, quality)

    @Test fun onlyInstalledVoicesOfThePageLanguageReceiveStableNumbers() {
        val source = listOf(voice("z"), voice("a"), voice("fr", Locale.FRANCE),
            voice("missing", installed = false), voice("a"), voice("cloud", network = true))
        val list = NarrationVoices(source, Locale.US, true)
        assertEquals(listOf("a", "z"), list.choices.map { it.id })
        assertEquals(list.choices, NarrationVoices(source.reversed(), Locale.US, true).choices)
        assertTrue(list.choices.none { it.needsNetwork })
    }

    @Test fun savedOfflineChoiceWinsButANetworkChoiceIsNeverRestored() {
        val list = NarrationVoices(listOf(voice("local"), voice("chosen", network = true)), Locale.US, true)
        assertEquals("local", list.initial("chosen")?.id)
        assertEquals(listOf("local"), list.choices.map { it.id })
        assertEquals("local", list.initial(null)?.id)
        assertEquals("local", list.initial("removed")?.id)
    }

    @Test fun noNetworkFallbackAndPrivateCannotRestoreANetworkChoice() {
        val source = listOf(voice("cloud", network = true), voice("local"))
        val privateList = NarrationVoices(source, Locale.US, true)
        val personalList = NarrationVoices(source, Locale.US, false)
        assertEquals(listOf("cloud", "local"), personalList.choices.map { it.id })
        assertEquals("local", personalList.initial("cloud")?.id)
        assertNull(NarrationVoices(listOf(voice("cloud", network = true)), Locale.US, false).initial(null))
        assertEquals(listOf("local"), privateList.choices.map { it.id })
        assertEquals("local", privateList.initial("cloud")?.id)
        assertNull(NarrationVoices(listOf(voice("cloud", network = true)), Locale.US, true).initial(null))
        assertTrue(NarrationVoices(source, Locale.JAPAN, true).choices.isEmpty())
    }

    @Test fun defaultStillPrefersAnOfflineCountryMatchThenQuality() {
        val list = NarrationVoices(listOf(voice("uk", Locale.UK, quality = 500),
            voice("us-low", quality = 100), voice("us", quality = 300)), Locale.US, false)
        assertEquals("us", list.initial(null)?.id)
    }

    @Test fun changingVoiceDiscardsOldLengthsWithoutLosingTheLogicalSentenceOrRate() {
        val cursor = ListenCursor(4)
        cursor.rendered(200)
        cursor.rendered(500)
        cursor.rendered(800)
        cursor.selectSentence(2)
        cursor.rate(1.4f)
        cursor.play()
        cursor.resetFrom(cursor.currentSentence)
        assertEquals(2, cursor.currentSentence)
        assertEquals(2, cursor.renderedCount)
        assertEquals(0L, cursor.renderedMillis)
        assertNull(cursor.point())
        assertFalse(cursor.playing)
        assertEquals(1.4f, cursor.speed)
        cursor.rendered(900)
        cursor.play()
        cursor.moveTo(250)
        assertEquals(SpeechPosition(2, 250), cursor.point())
        cursor.rendered(600)
        assertTrue(cursor.fullyRendered)
        cursor.selectSentence(3)
        assertEquals(SpeechPosition(3, 0), cursor.point())
        assertEquals(900L, cursor.positionMillis)
    }

    @Test fun anEarlierSentenceCanStartANewClockAndNoOldClipLengthSurvives() {
        val cursor = ListenCursor(5)
        cursor.resetFrom(3)
        cursor.rendered(400)
        cursor.resetFrom(1)
        assertEquals(1, cursor.currentSentence)
        assertEquals(0L, cursor.renderedMillis)
        assertFalse(cursor.fullyRendered)
        cursor.rendered(1200)
        assertEquals(SpeechPosition(1, 0), cursor.point())
        assertEquals(1200L, cursor.startOf(2))
        assertEquals(0L, cursor.startOf(1))
    }
}
