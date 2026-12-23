// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.test.InstrumentationTestCase
import org.lemma.browser.shell.pagetools.NarrationVoicePreferences
import java.util.Locale

/** The same preference boundary used by the real reader, with reserved synthetic languages only. */
@Suppress("DEPRECATION")
class B69VoiceChoiceTest : InstrumentationTestCase() {
    fun testPersonalChoiceReopensByLanguageAndPrivateCannotReadOrWriteIt() {
        val context = instrumentation.targetContext
        val first = Locale.forLanguageTag("qaa-AA")
        val sameLanguage = Locale.forLanguageTag("qaa-BB")
        val second = Locale.forLanguageTag("qab-AA")
        val preferences = context.getSharedPreferences("line_narration_voices", Context.MODE_PRIVATE)
        val previous = listOf("voice_qaa", "voice_qab").associateWith { preferences.getString(it, null) }
        try {
            val personal = NarrationVoicePreferences(context, false)
            personal.choose(first, "synthetic-voice-two")
            personal.choose(second, "synthetic-other-language")
            // Flush the asynchronous writes before the next store is made.
            assertTrue(preferences.edit().commit())
            val reopened = NarrationVoicePreferences(context, false)
            assertEquals("synthetic-voice-two", reopened.chosen(sameLanguage))
            assertEquals("synthetic-other-language", reopened.chosen(second))
            personal.choose(first, "synthetic-network-voice", needsNetwork = true)
            assertTrue(preferences.edit().commit())
            assertEquals("synthetic-voice-two", NarrationVoicePreferences(context, false).chosen(first))
            val privateChoice = NarrationVoicePreferences(context, true)
            assertNull(privateChoice.chosen(first))
            privateChoice.choose(first, "synthetic-private-voice")
            privateChoice.choose(first, "synthetic-network-voice", needsNetwork = true)
            assertEquals("synthetic-private-voice", privateChoice.chosen(sameLanguage))
            assertNull(NarrationVoicePreferences(context, true).chosen(first))
            assertEquals("synthetic-voice-two", NarrationVoicePreferences(context, false).chosen(first))
        } finally {
            val edit = preferences.edit()
            previous.forEach { (key, value) -> if (value == null) edit.remove(key) else edit.putString(key, value) }
            assertTrue(edit.commit())
        }
    }
}
