// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.agent.CompanionJpeg

/** Only the selected stills reach this boundary. No URI, video, playback or page capture is accepted. */
internal class VideoFileReview private constructor(
    val page: CompanionTab,
    val question: String,
    private val sources: MutableList<ByteArray>,
    private val authorized: () -> Boolean,
    private val dropped: () -> Unit,
) : AutoCloseable {
    @Volatile private var closed = false
    private var started = false
    private var ready: List<CaptureDraft>? = null

    /** The native check reads the selected page, owner and live session on the UI thread. */
    fun current(): Boolean = !closed && authorized() && !closed

    /** The worker owns one input at a time. Stop never waits for a decoder or overwrites its buffer. */
    fun prepare(encode: (ByteArray) -> CompanionJpeg?): List<CaptureDraft>? {
        val count = synchronized(this) {
            if (closed || started) return null
            started = true
            sources.size
        }
        val files = mutableListOf<CaptureDraft>()
        var published = false
        try {
            repeat(count) { index ->
                val input = synchronized(this) {
                    if (closed) return null
                    sources.set(index, ByteArray(0))
                }
                val photo = try { encode(input) ?: return null } finally { input.fill(0) }
                files += CaptureDraft(page, CaptureKind.FILE, safeTitle = "Photo", jpeg = photo)
            }
            return synchronized(this) {
                if (closed) return null
                // Keep a separate immutable-order snapshot even if the recipient copies the list.
                ready = files.toList()
                published = true
                files.toList()
            }
        } finally {
            if (!published) files.wipePhotos()
            synchronized(this) { clearSources() }
        }
    }

    /** Revalidate the exact list shown in the composer before every upload and the final message. */
    fun accepts(page: CompanionTab, drafts: List<CaptureDraft>): Boolean {
        if (page != this.page || !current()) return false
        return synchronized(this) {
            val snapshot = ready ?: return false
            !closed && snapshot.size == drafts.size && snapshot.indices.all { drafts[it] === snapshot[it] }
        }
    }

    private fun clearSources() {
        sources.forEach { it.fill(0) }
        sources.clear()
    }

    private fun List<CaptureDraft>.wipePhotos() = forEach { it.jpeg?.bytes?.fill(0) }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            clearSources()
            ready?.wipePhotos()
            ready = null
        }
        dropped()
    }

    companion object {
        fun take(
            page: CompanionTab, pictures: List<ByteArray>, question: String,
            current: () -> Boolean, dropped: () -> Unit,
        ): VideoFileReview? {
            // A single moment, four contact sheets, or up to nine individually chosen board frames.
            if (question.isNotEmpty() && !validQuestion(question) || pictures.size !in 1..9 ||
                pictures.sumOf { it.size.toLong() } > MAX_FILE_BYTES ||
                pictures.any { !handoffJpegInput(it) } || !current()) return null
            val copies = pictures.mapTo(mutableListOf()) { it.copyOf() }
            if (copies.any { !handoffJpegInput(it) } || !current()) {
                copies.forEach { it.fill(0) }
                return null
            }
            return VideoFileReview(page, question, copies, current, dropped)
        }
    }
}
