// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/** Small, memory-only first-party icons for successfully loaded Personal pages. */
internal class TabFaviconCache : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val icons = LruCache<String, Bitmap>(MAX_ORIGINS)
    private val missing = linkedSetOf<String>()
    private val requests = mutableMapOf<String, MutableList<(Bitmap?) -> Unit>>()
    private var closed = false

    fun origin(address: String): String? {
        val uri = webAddress(address) ?: return null
        return URI(uri.scheme, null, uri.host, uri.port, "/favicon.ico", null, null).toASCIIString()
    }

    fun get(address: String): Bitmap? = origin(address)?.let(icons::get)

    fun load(origin: String, ready: (Bitmap?) -> Unit) {
        if (closed) return
        val cached = icons.get(origin)
        if (cached != null || origin in missing) {
            ready(cached)
            return
        }
        requests[origin]?.let { it.add(ready); return }
        requests[origin] = mutableListOf(ready)
        worker.execute {
            val bitmap = try {
                fetch(origin)
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            }
            main.post {
                val callbacks = requests.remove(origin)
                if (closed) {
                    bitmap?.recycle()
                } else {
                    if (bitmap != null) icons.put(origin, bitmap)
                    else {
                        missing.add(origin)
                        if (missing.size > MAX_ORIGINS) missing.remove(missing.first())
                    }
                    callbacks?.forEach { it(bitmap) }
                }
            }
        }
    }

    private fun fetch(origin: String): Bitmap? {
        val connection = URI(origin).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            connection.setRequestProperty("Accept", "image/*")
            connection.setRequestProperty("Cookie", "")
            if (connection.responseCode != HttpURLConnection.HTTP_OK || connection.contentLength > MAX_ICON_BYTES) {
                return null
            }
            return connection.inputStream.use(::readIcon)?.let(::decode)
        } finally {
            connection.disconnect()
        }
    }

    private fun readIcon(input: InputStream): ByteArray? {
        val data = ByteArray(MAX_ICON_BYTES + 1)
        var size = 0
        while (size < data.size) {
            val count = input.read(data, size, data.size - size)
            if (count == -1) break
            size += count
        }
        return data.copyOf(size).takeIf { size in 1..MAX_ICON_BYTES }
    }

    private fun decode(data: ByteArray): Bitmap? = decodeImage(data, 0, data.size) ?: decodeIco(data)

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
        closed = true
        requests.clear()
        icons.evictAll()
        missing.clear()
        worker.shutdownNow()
    }

    private companion object {
        const val MAX_ORIGINS = 32
        const val MAX_ICON_BYTES = 64 * 1024
    }
}
