// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Serves a synthetic camera request and verifies a cookie through actual HTTP requests. */
internal class B32SiteFixture : AutoCloseable {
    private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val origin = "http://localhost:${listener.localPort}"
    val otherOrigin = "http://127.0.0.1:${listener.localPort}"

    @Volatile private var client: Socket? = null
    private val worker = thread(name = "B32 loopback fixture", isDaemon = true) {
        while (!listener.isClosed) {
            try {
                listener.accept().use { connection ->
                    client = connection
                    if (!listener.isClosed) serve(connection)
                }
            } catch (_: IOException) {
                // A speculative connection can close or time out before sending a request.
            } finally {
                client = null
            }
        }
    }

    private fun serve(connection: Socket) {
        connection.soTimeout = 2_000
        val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
        val request = input.readLine()?.split(' ') ?: return
        if (request.size != 3 || request[0] != "GET") return
        val headers = generateSequence(input::readLine).take(64).takeWhile(String::isNotEmpty).toList().asSequence()
        val cookiePresent = headers.filter { it.startsWith("Cookie:", ignoreCase = true) }
            .flatMap { it.substringAfter(':').split(';').asSequence() }
            .any { it.trim() == COOKIE }
        val path = request[1].substringBefore('?')
        val stage = request[1].substringAfter('?', "fixture").takeIf { SAFE_STAGE.matches(it) } ?: "fixture"
        val html = when (path) {
            "/b32/camera" -> CAMERA_PAGE
            "/b32/seed" -> "<!doctype html><title>B32 cookie seeded</title>"
            "/b32/read" -> "<!doctype html><title>B32 cookie $stage ${if (cookiePresent) "present" else "absent"}</title>"
            else -> "<!doctype html><title>Fixture route unavailable</title>"
        }
        val status = if (path in setOf("/b32/camera", "/b32/seed", "/b32/read")) "200 OK" else "404 Not Found"
        val body = html.toByteArray(Charsets.UTF_8)
        val cookieHeader = if (path == "/b32/seed") "Set-Cookie: $COOKIE; Path=/b32; HttpOnly; SameSite=Lax\r\n" else ""
        connection.getOutputStream().apply {
            write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'\r\n" +
                "Cache-Control: no-store\r\n$cookieHeader" +
                "Connection: close\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    override fun close() {
        listener.close()
        client?.close()
        worker.join(3_000)
        check(!worker.isAlive) { "The B32 HTTP fixture did not close" }
    }

    private companion object {
        const val COOKIE = "b32_fixture=seeded"
        val SAFE_STAGE = Regex("[a-z-]{1,32}")
        val CAMERA_PAGE = """
            <!doctype html>
            <html lang="en">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>B32 camera fixture</title>
            <button type="button" id="request">Request fixture camera</button>
            <script>
            document.getElementById("request").addEventListener("click", async () => {
                if (!window.isSecureContext || !navigator.mediaDevices) {
                    document.title = "B32 camera requires a secure context";
                    return;
                }
                try {
                    const stream = await navigator.mediaDevices.getUserMedia({video: true});
                    const hasLiveVideo = stream.getVideoTracks().some(track => track.readyState === "live");
                    stream.getTracks().forEach(track => track.stop());
                    document.title = hasLiveVideo ? "B32 camera granted" : "B32 camera inactive";
                } catch (error) {
                    document.title = "B32 camera " + error.name;
                }
            });
            </script>
            </html>
        """.trimIndent()
    }
}
