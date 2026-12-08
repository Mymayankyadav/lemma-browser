// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.Charset
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** One memory-only icon cache per mini window. Requests and callbacks belong to the selected Personal tab. */
internal class MiniFaviconLoader : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val workers = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(5), iconThreads("Mini browser icon"),
    )
    private val deadlines = ScheduledThreadPoolExecutor(1, iconThreads("Mini browser icon timeout")).apply {
        removeOnCancelPolicy = true
    }
    private val cache = MiniFaviconCache<Pair<URI, Fetch>, Bitmap>()
    private val declarations = MiniFaviconCache<URI, List<URI>>()
    @Volatile private var closed = false

    fun manifestIcon(address: String, manifest: JSONObject): String? {
        val icons = manifest.optJSONArray("icons") ?: return null
        for (index in 0 until minOf(icons.length(), 16)) {
            val icon = icons.optJSONObject(index) ?: continue
            val candidate = MiniFaviconPolicy.manifestIcon(address, icon.optString("src"), icon.optString("type"))
            if (candidate != null) return candidate.toASCIIString()
        }
        return null
    }

    /** Delivery is always asynchronous on the UI thread. Closing the handle invalidates the callback. */
    fun load(address: String, preferredIcon: String? = null, onIcon: (Bitmap?) -> Unit): AutoCloseable {
        val cancelled = AtomicBoolean()
        fun stale() = closed || cancelled.get()
        fun deliver(icon: Bitmap?) { main.post { if (!stale()) onIcon(icon) } }

        val fallback = MiniFaviconPolicy.defaultIcon(address)
        val preferred = preferredIcon?.let { MiniFaviconPolicy.manifestIcon(address, it, "") }
        val document = MiniFaviconPolicy.documentForHead(address)
        val task = FutureTask<Unit> {
            val icon = preferred?.let { cachedIcon(it, Fetch.ICON, ::stale) }
                ?: document?.let { cachedDeclarations(it, ::stale) }?.firstNotNullOfOrNull { candidate ->
                    cachedIcon(candidate, Fetch.DECLARED_ICON, ::stale)
                }
                ?: fallback?.let { cachedIcon(it, Fetch.ICON, ::stale) }
            if (!stale()) deliver(icon)
        }
        try {
            if (!closed) workers.execute(task)
        } catch (_: RejectedExecutionException) {
            deliver(null)
        }
        return AutoCloseable {
            cancelled.set(true)
            task.cancel(true)
            workers.remove(task)
        }
    }

    override fun close() {
        closed = true
        workers.shutdownNow()
        // Keep the timeouts of any active connections scheduled so their sockets still close.
        deadlines.shutdown()
        cache.clear()
        declarations.clear()
    }

    private fun cachedIcon(address: URI, fetch: Fetch, stale: () -> Boolean): Bitmap? {
        if (stale()) return null
        val key = address to fetch
        cache.get(key)?.let { return it.value }
        val icon = request(address, fetch, stale) { connection, _, deadline -> readIcon(connection, deadline, stale) }
            ?.let(::decode)
        if (!stale()) cache.put(key, icon)
        return icon
    }

    private fun cachedDeclarations(address: URI, stale: () -> Boolean): List<URI> {
        if (stale()) return emptyList()
        declarations.get(address)?.let { return it.value.orEmpty() }
        val links = request(address, Fetch.HTML_HEAD, stale) { connection, finalAddress, deadline ->
            readHead(connection, finalAddress, deadline, stale)
        }
        if (!stale()) declarations.put(address, links?.takeIf { it.isNotEmpty() })
        return links.orEmpty()
    }

    private fun <T> request(
        address: URI,
        fetch: Fetch,
        stale: () -> Boolean,
        read: (HttpURLConnection, URI, Long) -> T?,
    ): T? = try {
        // The platform loader never borrows a Gecko session or an app-wide cookie jar.
        if (CookieHandler.getDefault() == null) followRedirects(address, fetch, stale, read) else null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: RejectedExecutionException) {
        null
    }

    private fun <T> followRedirects(
        address: URI,
        fetch: Fetch,
        stale: () -> Boolean,
        read: (HttpURLConnection, URI, Long) -> T?,
    ): T? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(fetch.timeoutMs)
        var next = address
        repeat(MiniFaviconPolicy.MAX_REDIRECTS + 1) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0 || stale()) return null
            val ioTimeout = TimeUnit.NANOSECONDS.toMillis(remaining).coerceIn(1L, IO_TIMEOUT_MS).toInt()
            val connection = next.toURL().openConnection() as HttpURLConnection
            val timeout = deadlines.schedule({ connection.disconnect() }, remaining, TimeUnit.NANOSECONDS)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = ioTimeout
                connection.readTimeout = ioTimeout
                connection.setRequestProperty("Accept", fetch.accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (fetch == Fetch.HTML_HEAD) {
                    connection.setRequestProperty("Range", "bytes=0-${MiniFaviconPolicy.MAX_HEAD_BYTES - 1}")
                }
                if (stale() || System.nanoTime() >= deadline) return null
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return read(connection, next, deadline)
                    HttpURLConnection.HTTP_PARTIAL -> return if (fetch == Fetch.HTML_HEAD &&
                        connection.getHeaderField("Content-Range")?.startsWith("bytes 0-", ignoreCase = true) == true) {
                        read(connection, next, deadline)
                    } else null
                    301, 302, 303, 307, 308 ->
                        next = MiniFaviconPolicy.redirect(next, connection.getHeaderField("Location"), fetch.includeQuery)
                            ?: return null
                    else -> return null
                }
            } finally {
                timeout.cancel(false)
                connection.disconnect()
            }
        }
        return null
    }

    private fun readHead(
        connection: HttpURLConnection,
        address: URI,
        deadline: Long,
        stale: () -> Boolean,
    ): List<URI>? {
        val contentType = connection.getHeaderField("Content-Type")
        if (!MiniFaviconPolicy.allowsDocumentType(contentType)) return null
        val charset = charsetParameter.find(contentType.orEmpty())?.groupValues?.get(1)
            ?.let { name -> runCatching { Charset.forName(name) }.getOrNull() } ?: Charsets.UTF_8
        return connection.inputStream.use { source ->
            val buffer = ByteArray(MiniFaviconPolicy.MAX_HEAD_BYTES)
            var size = 0
            var icons = emptyList<URI>()
            while (size < buffer.size && !stale() && System.nanoTime() < deadline) {
                val count = source.read(buffer, size, minOf(2_048, buffer.size - size))
                if (count < 0) break
                size += count
                val head = parseMiniFaviconHead(address, String(buffer, 0, size, charset))
                icons = head.icons
                if (head.complete) break
            }
            icons.takeUnless { stale() || System.nanoTime() >= deadline }
        }
    }

    private fun readIcon(connection: HttpURLConnection, deadline: Long, stale: () -> Boolean): ByteArray? {
        if (connection.contentLengthLong > MiniFaviconPolicy.MAX_BYTES ||
            !MiniFaviconPolicy.allowsContentType(connection.contentType)) return null
        return connection.inputStream.use { source ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!stale() && System.nanoTime() < deadline) {
                val limit = minOf(buffer.size, MiniFaviconPolicy.MAX_BYTES + 1 - output.size())
                val count = source.read(buffer, 0, limit)
                if (count < 0) return@use output.toByteArray()
                output.write(buffer, 0, count)
                if (output.size() > MiniFaviconPolicy.MAX_BYTES) return@use null
            }
            null
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? = when (faviconEncoding(bytes)) {
        MiniFaviconEncoding.BITMAP -> decodeBitmap(bytes, 0, bytes.size)
        MiniFaviconEncoding.ICO -> {
            val frames = faviconIcoFrames(bytes).sortedBy { abs(maxOf(it.width, it.height) - DISPLAY_SIZE) }.take(4)
            frames.firstNotNullOfOrNull { frame ->
                if (frame.length >= 8 && hasPngSignature(bytes, frame.offset)) {
                    decodeBitmap(bytes, frame.offset, frame.length)
                } else {
                    faviconIcoPixels(bytes, frame)?.let { pixels ->
                        Bitmap.createBitmap(pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                    }
                }
            }
        }
        null -> null
    }

    private fun decodeBitmap(bytes: ByteArray, offset: Int, length: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, offset, length, options)
        if (options.outWidth !in 1..1024 || options.outHeight !in 1..1024) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > DISPLAY_SIZE * 2) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return BitmapFactory.decodeByteArray(bytes, offset, length, options)
    }

    private enum class Fetch(val accept: String, val timeoutMs: Long, val includeQuery: Boolean) {
        ICON(MiniFaviconPolicy.accept, 3_000L, true),
        DECLARED_ICON(MiniFaviconPolicy.accept, 1_500L, false),
        HTML_HEAD("text/html, application/xhtml+xml", 1_500L, false),
    }

    private companion object {
        const val IO_TIMEOUT_MS = 1_500L
        const val DISPLAY_SIZE = 64
        val charsetParameter = Regex("(?:^|;)\\s*charset\\s*=\\s*[\"']?([a-z0-9._-]{1,40})", RegexOption.IGNORE_CASE)

        fun iconThreads(name: String) = ThreadFactory { task -> Thread(task, name).apply { isDaemon = true } }
    }
}
