// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache

/** Small icons for each live document, scoped to this tray and cleared on Private lock. */
internal class TabFaviconCache : AutoCloseable {
    private val icons = LruCache<String, Bitmap>(MAX_ORIGINS)
    fun get(address: String): Bitmap? = icons.get(address.substringBefore('#'))
    fun put(address: String, icon: Bitmap) { icons.put(address, icon) }
    fun clear() = icons.evictAll()
    fun decode(data: ByteArray): Bitmap? = if (data.size !in 1..MAX_ICON_BYTES) null
        else decodeImage(data, 0, data.size) ?: decodeIco(data)

    // ICO containers can carry PNGs or traditional DIB frames.
    private fun decodeIco(data: ByteArray): Bitmap? {
        for (frame in faviconIcoFrames(data)) {
            decodeImage(data, frame.offset, frame.length)?.let { return it }
            faviconIcoPixels(data, frame)?.let {
                val image = Bitmap.createBitmap(it, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                if (maxOf(frame.width, frame.height) <= 48) return image
                val scale = 48f / maxOf(frame.width, frame.height)
                val small = Bitmap.createScaledBitmap(image, (frame.width * scale).toInt().coerceAtLeast(1),
                    (frame.height * scale).toInt().coerceAtLeast(1), true)
                image.recycle()
                return small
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
