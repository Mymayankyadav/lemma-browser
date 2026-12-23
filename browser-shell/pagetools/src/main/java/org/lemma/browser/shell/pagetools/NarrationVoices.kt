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
            (!it.needsNetwork || (NETWORK_VOICES_ENABLED && !privateMode))
    }.distinctBy { it.id }.sortedWith(compareBy({ it.locale.toLanguageTag() }, { it.id }))

    /** An absent saved voice never silently replaces an offline voice with a network voice. */
    fun initial(preferred: String?): NarrationVoiceOption? =
        choices.firstOrNull { it.id == preferred && !it.needsNetwork } ?: choices.filterNot { it.needsNetwork }
            .maxWithOrNull(compareBy({ it.locale.country == locale.country }, { it.quality }))
    private companion object { const val NETWORK_VOICES_ENABLED = false }
}
