// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.util.Locale

/** A platform voice name is kept locally; only the numbered label appears in the reader. */
internal data class NarrationVoiceOption(
    val id: String,
    val locale: Locale,
    val needsNetwork: Boolean,
    val installed: Boolean,
    val quality: Int,
)

internal class NarrationVoices(available: List<NarrationVoiceOption>, private val locale: Locale,
    privateMode: Boolean) {
    val choices = available.filter {
        it.id.isNotEmpty() && it.installed && it.locale.language == locale.language &&
            (!it.needsNetwork || !privateMode)
    }.distinctBy { it.id }.sortedWith(compareBy({ it.locale.toLanguageTag() }, { it.id }))

    /** An absent saved voice never silently replaces an offline voice with a network voice. */
    fun initial(preferred: String?): NarrationVoiceOption? =
        choices.firstOrNull { it.id == preferred && !it.needsNetwork } ?: choices.filterNot { it.needsNetwork }
            .maxWithOrNull(compareBy({ it.locale.country == locale.country }, { it.quality }))
}

/** A sample and permission to read this article are distinct, object-local choices. */
internal class NarrationVoiceSession(
    private val catalog: NarrationVoices,
    preferred: String?,
    private val sampleSentence: String,
) {
    var selected: NarrationVoiceOption? = catalog.initial(preferred)
        private set
    var candidate: NarrationVoiceOption? = null
        private set
    private var articleConsent: String? = null

    fun preview(id: String, pageSentence: String, online: Boolean): NarrationVoiceRequest {
        val voice = catalog.choices.firstOrNull { it.id == id } ?: return NarrationVoiceRequest.Unavailable
        candidate = voice.takeIf { it.needsNetwork }
        if (!voice.needsNetwork) {
            selected = voice
            articleConsent = null
        }
        return request(voice, if (voice.needsNetwork) sampleSentence else pageSentence, true, online)
    }

    /** Called only by the separate, explicit article button, never by preview completion. */
    fun useForArticle(id: String): Boolean {
        val voice = candidate?.takeIf { it.id == id && it.needsNetwork } ?: return false
        selected = voice
        articleConsent = voice.id
        candidate = null
        return true
    }

    fun article(pageSentence: String, online: Boolean): NarrationVoiceRequest {
        val voice = selected ?: return NarrationVoiceRequest.Unavailable
        if (voice.needsNetwork && articleConsent != voice.id) return NarrationVoiceRequest.Unavailable
        return request(voice, pageSentence, false, online)
    }

    fun dismissPreview() { candidate = null }

    private fun request(voice: NarrationVoiceOption, text: String, preview: Boolean,
        online: Boolean): NarrationVoiceRequest = when {
        voice.needsNetwork && !online -> NarrationVoiceRequest.NeedsInternet
        text.isBlank() -> NarrationVoiceRequest.Unavailable
        else -> NarrationVoiceRequest.Speak(voice, text, preview)
    }
}

internal sealed interface NarrationVoiceRequest {
    data class Speak(val voice: NarrationVoiceOption, val text: String, val preview: Boolean) : NarrationVoiceRequest
    data object NeedsInternet : NarrationVoiceRequest
    data object Unavailable : NarrationVoiceRequest
}
