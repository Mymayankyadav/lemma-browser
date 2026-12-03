// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Serves one immutable page on a disposable IPv4 loopback port. There is no proxy or upload route. */
internal class B1LoopbackPage(private val page: ByteArray) : Closeable {
    private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${listener.localPort}/b1.html"
    private val worker = thread(name = "B1 fixture HTTP") {
        while (!listener.isClosed) {
            try {
                listener.accept().use { socket ->
                    socket.soTimeout = 1000
                    val request = readHeader(socket.getInputStream().buffered())
                    val firstLine = request?.substringBefore("\r\n")
                    val found = firstLine == "GET /b1.html HTTP/1.1" || firstLine == "GET /b1.html HTTP/1.0"
                    val status = if (found) "200 OK" else "404 Not Found"
                    val size = if (found) page.size else 0
                    val headers = "HTTP/1.1 $status\r\nContent-Length: $size\r\n" +
                        "Content-Type: text/html; charset=utf-8\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                        "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; " +
                        "base-uri 'none'; form-action 'none'\r\n\r\n"
                    socket.getOutputStream().buffered().use { output ->
                        output.write(headers.toByteArray(Charsets.US_ASCII))
                        if (found) output.write(page)
                    }
                }
            } catch (failure: IOException) {
                if (!listener.isClosed) Log.w("LemmaB1", "Local fixture connection ended: ${failure.javaClass.simpleName}")
            }
        }
    }

    private fun readHeader(input: InputStream): String? {
        val bytes = ByteArray(4096)
        for (index in bytes.indices) {
            val value = input.read()
            if (value < 0) return null
            bytes[index] = value.toByte()
            if (index >= 3 && bytes[index - 3] == 13.toByte() && bytes[index - 2] == 10.toByte() &&
                bytes[index - 1] == 13.toByte() && bytes[index] == 10.toByte()
            ) return String(bytes, 0, index + 1, Charsets.US_ASCII)
        }
        return null
    }

    override fun close() {
        listener.close()
        worker.join(2000)
        check(!worker.isAlive && listener.isClosed) { "The B1 loopback server did not stop" }
    }
}
