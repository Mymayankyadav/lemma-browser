// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil

/** An estimate from unread words. Audio duration supplies only progress within the current sentence. */
internal class NarrationTime(private val words: IntArray) {
    private val after = LongArray(words.size + 1)

    init {
        require(words.all { it >= 0 })
        for (i in words.indices.reversed()) after[i] = after[i + 1] + words[i]
    }

    fun secondsLeft(sentence: Int, fractionRead: Double, speed: Float): Int? {
        if (!speed.isFinite() || speed <= 0f) return null
        if (words.isEmpty() || sentence >= words.size) return 0
        val index = sentence.coerceAtLeast(0)
        val fraction = if (fractionRead.isFinite()) fractionRead.coerceIn(0.0, 1.0) else 0.0
        val remaining = after[index + 1] + ceil(words[index] * (1.0 - fraction)).toLong()
        val rounded = ceil(remaining * 60.0 / (160.0 * speed) / 10.0) * 10.0
        return rounded.takeIf { it <= Int.MAX_VALUE }?.toInt()
    }

    companion object {
        fun from(text: String, sentences: List<SpeechSentence>, locale: Locale): NarrationTime {
            val iterator = BreakIterator.getWordInstance(locale)
            return NarrationTime(sentences.map { sentence ->
                val part = text.substring(sentence.start, sentence.end)
                iterator.setText(part)
                var count = 0
                var start = iterator.first()
                var end = iterator.next()
                while (end != BreakIterator.DONE) {
                    var at = start
                    var word = false
                    while (at < end) {
                        val point = part.codePointAt(at)
                        if (Character.isLetterOrDigit(point)) word = true
                        at += Character.charCount(point)
                    }
                    if (word) count++
                    start = end
                    end = iterator.next()
                }
                count
            }.toIntArray())
        }
    }
}
