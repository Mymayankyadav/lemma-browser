// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Small icons for each live document, scoped to this tray and cleared on Private lock. */
internal class TabFaviconCache : AutoCloseable {
    private val icons = LruCache<String, Bitmap>(MAX_ORIGINS)
    fun get(address: String): Bitmap? = icons.get(address)
    fun put(address: String, icon: Bitmap) { icons.put(address, icon) }
    fun clear() = icons.evictAll()
    fun decode(data: ByteArray): Bitmap? = if (data.size !in 1..MAX_ICON_BYTES) null
        else decodeImage(data, 0, data.size) ?: decodeIco(data)

    // Modern .ico containers often carry one PNG for each density.
    private fun decodeIco(data: ByteArray): Bitmap? {
        if (data.size < 6) return null
        val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.getShort(0).toInt() != 0 || bytes.getShort(2).toInt() != 1) return null
        val images = bytes.getShort(4).toInt()
        if (images !in 1..64 || data.size < 6 + images * 16) return null
        for (index in 0 until images) {
            val entry = 6 + index * 16
            val length = bytes.getInt(entry + 8)
            val offset = bytes.getInt(entry + 12)
            if (offset in 0 until data.size && length in 1..data.size - offset) {
                decodeImage(data, offset, length)?.let { return it }
            }
        }
        return null
    }

    private fun decodeImage(data: ByteArray, offset: Int, length: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, offset, length, options)
        if (options.outWidth !in 1..1024 || options.outHeight !in 1..1024) return null
        options.inJustDecodeBounds = false
        val longest = maxOf(options.outWidth, options.outHeight)
        while (longest / options.inSampleSize.coerceAtLeast(1) > 48) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        return BitmapFactory.decodeByteArray(data, offset, length, options)
    }

    override fun close() {
        clear()
    }

    private companion object {
        const val MAX_ORIGINS = 32
        const val MAX_ICON_BYTES = 64 * 1024
    }
}
