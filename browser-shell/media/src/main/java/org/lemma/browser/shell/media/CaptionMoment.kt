// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.lemma.browser.shell.companionMediaSeekPosition

/** A display row keeps the exact decoded time, including a fractional start. */
internal data class CaptionMoment(val seconds: Double, val sentence: String)

internal class CaptionSearch private constructor(private val rows: List<CaptionMoment>) {
    fun matching(query: String): List<CaptionMoment> {
        val phrase = query.trim()
        return if (phrase.isEmpty()) rows else rows.filter { it.sentence.contains(phrase, ignoreCase = true) }
    }

    companion object {
        private val controls = Regex("[\\p{Cc}\\p{Cf}]+")
        fun read(duration: Double, cues: List<CaptionMoment>): CaptionSearch? {
            if (cues.size !in 1..1000) return null
            var total = 0
            val rows = cues.mapNotNull { cue ->
                total += cue.sentence.length
                if (total > 35_000 || cue.sentence.length > 1_000) return null
                val second = companionMediaSeekPosition(cue.seconds, duration, true) ?: return@mapNotNull null
                val sentence = controls.replace(cue.sentence, " ").trim().ifEmpty { return@mapNotNull null }
                CaptionMoment(second, sentence)
            }
            return rows.takeIf { it.isNotEmpty() }?.let { CaptionSearch(it) }
        }
    }
}
