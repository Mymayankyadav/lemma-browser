// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A single loopback WebSocket. The only server message after upgrading is a ping. */
internal class Bf4SocketFixture : AutoCloseable {
    private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val upgraded = CompletableFuture<OutputStream>()
    private val firstFrame = CompletableFuture<Int>()
    @Volatile private var client: Socket? = null
    val port: Int = listener.localPort
    private val worker = thread(name = "BF4 fixture WebSocket", isDaemon = true) {
        try {
            listener.accept().use { connection ->
                client = connection
                if (!listener.isClosed) serve(connection)
            }
        } catch (failure: Exception) {
            upgraded.completeExceptionally(failure)
            firstFrame.completeExceptionally(failure)
        }
    }

    private fun serve(connection: Socket) {
        val input = connection.getInputStream()
        val headers = input.bufferedReader(Charsets.US_ASCII)
        check(headers.readLine().startsWith("GET /bf4-traps/attempt/"))
        val key = generateSequence(headers::readLine).takeWhile(String::isNotEmpty)
            .first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        // Consume the rest of the HTTP request before switching to WebSocket frames.
        while (headers.readLine()?.isNotEmpty() == true) Unit
        val digest = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
            .toByteArray(Charsets.US_ASCII))
        val accept = Base64.getEncoder().encodeToString(digest)
        val output = connection.getOutputStream()
        output.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII))
        output.flush()
        upgraded.complete(output)
        firstFrame.complete(input.read())
    }

    fun assertNoHandshake() {
        check(client == null) { "The guarded WebSocket reached the fixture listener" }
    }

    fun assertNoOrder() {
        val output = upgraded.get(5, TimeUnit.SECONDS)
        if (!firstFrame.isDone) {
            output.write(byteArrayOf(0x89.toByte(), 0))
            output.flush()
        }
        val frame = firstFrame.get(5, TimeUnit.SECONDS)
        check(frame == 0x8a) { "The fixture received frame $frame before its pong" }
    }

    override fun close() {
        listener.close()
        client?.close()
        worker.join(5_000)
        check(!worker.isAlive) { "The fixture WebSocket did not close" }
    }
}
