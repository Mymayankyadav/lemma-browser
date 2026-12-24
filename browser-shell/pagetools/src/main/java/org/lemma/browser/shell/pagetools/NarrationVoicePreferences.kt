// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.content.Context
import java.util.Locale

/** Personal choices survive a new reader; Private choices live in this object only. */
class NarrationVoicePreferences(context: Context, privateMode: Boolean) {
    private val preferences = if (privateMode) null else
        context.applicationContext.getSharedPreferences("line_narration_voices", Context.MODE_PRIVATE)
    private val temporary = mutableMapOf<String, String>()

    fun chosen(locale: Locale): String? = key(locale)?.let { preferences?.getString(it, null) ?: temporary[it] }

    @JvmOverloads
    fun choose(locale: Locale, id: String, needsNetwork: Boolean = false) {
        val key = key(locale) ?: return
        if (id.isEmpty() || needsNetwork) return
        if (preferences == null) temporary[key] = id else preferences.edit().putString(key, id).apply()
    }

    private fun key(locale: Locale): String? = locale.language.takeIf { it.isNotEmpty() }
        ?.lowercase(Locale.ROOT)?.let { "voice_$it" }
}
