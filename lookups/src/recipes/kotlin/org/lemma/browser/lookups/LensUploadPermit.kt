// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI

/** Issued for one consented run. Staging in the isolated process and releasing a POST are distinct. */
internal class LensUploadPermit(jpeg: ByteArray, private val liveRule: () -> Boolean) : AutoCloseable {
    private val pixels = jpeg.copyOf()
    val length = pixels.size
    private var released = false
    private var prepared = false
    private var closed = false
    private var offset = 0

    fun permits(): Boolean = runCatching { liveRule() }.getOrDefault(false) && synchronized(this) { !closed }

    fun prepare(): Boolean {
        if (!permits()) return false
        return synchronized(this) {
            if (closed || prepared) false else {
                prepared = true
                true
            }
        }
    }

    fun release(): Boolean {
        val allowed = permits()
        return synchronized(this) {
            if (closed || released || !prepared || offset != length) false else {
                released = true
                allowed
            }
        }
    }

    @Synchronized
    fun next(at: Int): ByteArray? {
        if (closed || !prepared || at != offset || offset >= length) return null
        val end = minOf(length, offset + PAGE_BYTES)
        return pixels.copyOfRange(offset, end).also {
            pixels.fill(0, offset, end)
            offset = end
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        pixels.fill(0)
    }

    companion object {
        const val ORIGIN = "https://lens.google.com"
        const val ENDPOINT = "$ORIGIN/v3/upload"
        const val PAGE_BYTES = 24_576

        fun isJpeg(bytes: ByteArray): Boolean = bytes.size in 4..ProvenanceRun.MAX_JPEG_BYTES &&
            bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()

        fun receipt(value: String?): URI? = ProvenanceAddresses.document(value)?.takeIf {
            it.path == "/search" && ImageSearchEngine.GOOGLE_LENS.owns(it)
        }
    }
}
