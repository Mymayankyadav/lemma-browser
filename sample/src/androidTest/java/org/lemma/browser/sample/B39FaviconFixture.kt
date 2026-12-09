// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A private loopback origin with a standard link icon and no default favicon route. */
internal class B39FaviconFixture(page: ByteArray) : Closeable {
    val iconColor = Color.rgb(211, 54, 126)
    private val page = page.toString(Charsets.UTF_8).let {
        check(it.contains("<title>"))
        it.replaceFirst("<title>", "<link rel=\"icon\" href=\"assets/icon.png\">\n<title>")
    }.toByteArray()
    private val icon = ByteArrayOutputStream().also { output ->
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(iconColor)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        } finally {
            bitmap.recycle()
        }
    }.toByteArray()
    private val requests = AtomicInteger()
    val iconRequests: Int get() = requests.get()
    private val documentLoads = AtomicInteger()
    val documentRequests: Int get() = documentLoads.get()
    private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${listener.localPort}/b39.html"
    @Volatile private var connected: Socket? = null
    private val worker = thread(name = "B39 favicon fixture", isDaemon = true) {
        while (!listener.isClosed) {
            try {
                listener.accept().use { client ->
                    connected = client
                    if (!listener.isClosed) serve(client)
                }
            } catch (_: IOException) {
                // A speculative Gecko connection or a cancelled favicon may close early.
            } finally {
                connected = null
            }
        }
    }

    private fun serve(client: Socket) {
        client.soTimeout = 1_000
        val path = requestPath(client.getInputStream().buffered())
        val (status, type, body) = when (path) {
            "/b39.html" -> {
                documentLoads.incrementAndGet()
                Triple("200 OK", "text/html; charset=utf-8", page)
            }
            "/assets/icon.png" -> {
                requests.incrementAndGet()
                Triple("200 OK", "image/png", icon)
            }
            else -> Triple("404 Not Found", "text/plain", byteArrayOf())
        }
        val headers = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Connection: close\r\nCache-Control: no-store\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; img-src 'self'; connect-src 'self'\r\n\r\n"
        client.getOutputStream().buffered().use { output ->
            output.write(headers.toByteArray(Charsets.US_ASCII))
            output.write(body)
        }
    }

    private fun requestPath(input: InputStream): String? {
        val buffer = ByteArray(4096)
        for (index in buffer.indices) {
            val next = input.read()
            if (next < 0) return null
            buffer[index] = next.toByte()
            if (index >= 3 && buffer[index - 3] == 13.toByte() && buffer[index - 2] == 10.toByte() &&
                buffer[index - 1] == 13.toByte() && buffer[index] == 10.toByte()) {
                val request = String(buffer, 0, index + 1, Charsets.US_ASCII).substringBefore("\r\n").split(' ', limit = 3)
                return request.getOrNull(1)?.takeIf { request.first() == "GET" }
            }
        }
        return null
    }

    override fun close() {
        listener.close()
        connected?.close()
        worker.join(2_000)
        check(!worker.isAlive) { "The favicon fixture did not stop" }
    }
}
