// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.BreakIterator
import java.util.Locale

/** Payload delivered only for an explicit Send to Reader action. */
data class ReaderArticle(val title: String, val url: String, val text: String)

typealias SendToReader = (ReaderArticle) -> Unit

internal data class SpeechSentence(val start: Int, val end: Int)

/** Offsets use the same UTF-16 indices that Gecko, Android TTS and the reader view use. */
internal fun speechSentences(text: String, locale: Locale): List<SpeechSentence> = buildList {
    val iterator = BreakIterator.getSentenceInstance(locale)
    iterator.setText(text)
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        var next = start
        while (next < end) {
            var limit = minOf(next + 3000, end)
            if (limit < end && Character.isLowSurrogate(text[limit])) limit--
            val raw = text.substring(next, limit)
            val sentence = raw.trim()
            if (sentence.isNotEmpty()) {
                val offset = next + raw.indexOf(sentence)
                add(SpeechSentence(offset, offset + sentence.length))
            }
            next = limit
        }
        start = end
        end = iterator.next()
    }
}

internal data class SpeechPosition(val sentence: Int, val offsetMillis: Long)

internal class ListenCursor(private val sentenceCount: Int) {
    private val ends = mutableListOf<Long>()
    var firstSentence = 0
        private set
    val renderedCount get() = firstSentence + ends.size
    val renderedMillis get() = ends.lastOrNull() ?: 0L
    val fullyRendered get() = renderedCount == sentenceCount
    var playing = false
        private set
    var positionMillis = 0L
        private set
    var speed = 1.0f
        private set

    fun rendered(durationMillis: Long) {
        check(!fullyRendered && durationMillis > 0)
        ends += renderedMillis + durationMillis
        moveTo(positionMillis)
    }

    fun startOf(sentence: Int): Long = ends.getOrNull(sentence - firstSentence - 1) ?: 0L

    fun point(): SpeechPosition? {
        if (positionMillis >= renderedMillis) return null
        val result = ends.binarySearch(positionMillis + 1)
        val sentence = firstSentence + if (result >= 0) result else -result - 1
        return SpeechPosition(sentence, positionMillis - startOf(sentence))
    }

    /** A different voice has different audio lengths. Keep its first logical sentence, not old times. */
    fun resetFrom(sentence: Int) {
        ends.clear()
        firstSentence = sentence.coerceIn(0, (sentenceCount - 1).coerceAtLeast(0))
        positionMillis = 0L
        playing = false
    }

    fun play() {
        if (fullyRendered && positionMillis == renderedMillis) positionMillis = 0L
        playing = sentenceCount > 0
    }

    fun pause() { playing = false }
    /** The first sentence beyond the prepared audio can be selected while it is being synthesized. */
    val currentSentence get() = (point()?.sentence ?: renderedCount).coerceAtMost(lastSentence)
    val lastSentence get() = minOf(renderedCount, (sentenceCount - 1).coerceAtLeast(0))

    fun selectSentence(index: Int) {
        moveTo(startOf(index.coerceIn(0, lastSentence)))
    }

    fun seek(seconds: Int) { moveTo(positionMillis + seconds * 1000L) }

    fun moveTo(millis: Long) {
        positionMillis = millis.coerceAtLeast(0)
        if (fullyRendered) positionMillis = positionMillis.coerceAtMost(renderedMillis)
    }

    fun rate(value: Float) { speed = if (value.isFinite()) value.coerceIn(0.8f, 2f) else 1f }
}

/** Android's file synthesis callback writes little-endian PCM WAV. */
internal fun renderedSpeechMillis(header: ByteArray): Long? {
    if (header.size != 44 || header.decodeToString(0, 4) != "RIFF" ||
        header.decodeToString(36, 40) != "data") return null
    val data = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val bytesPerSecond = data.getInt(28).toLong()
    val audioBytes = data.getInt(40).toLong()
    if (bytesPerSecond <= 0 || audioBytes <= 0) return null
    return ((audioBytes * 1000) / bytesPerSecond).coerceAtLeast(1L)
}
