// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.guard.NetworkDecision

/** The consented upload has one destination. All result reads use the isolated document guard. */
internal class ProvenanceNetwork(private val executor: Executor, private val audit: NetworkAudit) {
    fun upload(jpeg: ByteArray): CompletableFuture<URI?> {
        if (!isJpeg(jpeg)) return CompletableFuture.completedFuture(null)
        // This worker owns its copy. The consent state can dispose of the original once this completes.
        val image = jpeg.copyOf()
        return work(cleanup = { image.fill(0) }) { socket, active ->
            val response = upload(socket, image, active)
            if (response.status !in setOf(302, 303)) return@work null
            redirect(LENS_UPLOAD, response.location)
                ?.takeIf { it.path == "/search" && ImageSearchEngine.GOOGLE_LENS.owns(it) }
        }
    }

    fun publicHost(host: String): CompletableFuture<Boolean> = CompletableFuture.supplyAsync({
        runCatching { publicAddresses(host).isNotEmpty() }.getOrDefault(false)
    }, executor)

    private fun <T> work(
        cleanup: () -> Unit = {},
        block: (AtomicReference<Socket?>, () -> Boolean) -> T,
    ): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        val open = AtomicReference<Socket?>()
        result.whenComplete { _, _ -> if (result.isCancelled) closeSocket(open.getAndSet(null)) }
        executor.execute {
            try {
                if (!result.isDone) result.complete(block(open) { !result.isDone })
            } catch (failure: Exception) {
                result.completeExceptionally(failure)
            } finally {
                cleanup()
                closeSocket(open.getAndSet(null))
            }
        }
        return result
    }

    private data class Response(val status: Int, val location: String?)

    private fun upload(
        open: AtomicReference<Socket?>,
        jpeg: ByteArray,
        active: () -> Boolean,
    ): Response {
        val address = LENS_UPLOAD
        val peer = publicAddresses(address.host).first()
        val raw = Socket()
        open.set(raw)
        try {
            check(active())
            raw.connect(InetSocketAddress(peer, 443), NETWORK_TIMEOUT_MS)
            raw.soTimeout = NETWORK_TIMEOUT_MS
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            return (factory.createSocket(raw, address.host, 443, true) as SSLSocket).use { tls ->
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.soTimeout = NETWORK_TIMEOUT_MS
                tls.startHandshake()
                check(tls.inetAddress == peer && active())
                val origin = "https://${address.host}"
                audit.record(NetworkDecision("provenance", UUID.randomUUID().toString(), "POST", "no-tab", null,
                    origin, NetworkAuditPhase.PRE_RELEASE, "owner-lens-upload", 0))
                check(active())
                val request = "POST ${address.rawPath} HTTP/1.1\r\n" +
                    "Host: ${address.host}\r\nConnection: close\r\nAccept: text/html\r\n" +
                    "User-Agent: Mozilla/5.0 (Android) Gecko/145.0 Firefox/145.0\r\n"
                val output = tls.outputStream
                val boundary = "lemma-${UUID.randomUUID()}"
                val start = "--$boundary\r\nContent-Disposition: form-data; name=\"encoded_image\"; " +
                    "filename=\"image.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n"
                val end = "\r\n--$boundary--\r\n"
                val length = start.length + jpeg.size + end.length
                val extra = "Content-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: $length\r\n\r\n"
                output.write((request + extra + start).toByteArray(Charsets.US_ASCII))
                output.write(jpeg)
                output.write(end.toByteArray(Charsets.US_ASCII))
                output.flush()
                response(BufferedInputStream(tls.inputStream))
            }
        } finally {
            closeSocket(raw)
            open.compareAndSet(raw, null)
        }
    }

    private fun response(input: InputStream): Response {
        var budget = 24_576
        val deadline = System.nanoTime() + NETWORK_TIMEOUT_MS * 1_000_000L
        fun line(): String {
            val out = StringBuilder()
            while (budget-- > 0 && System.nanoTime() < deadline) {
                val byte = input.read()
                if (byte == '\r'.code) {
                    check(budget-- > 0 && input.read() == '\n'.code)
                    return out.toString()
                }
                check(byte == '\t'.code || byte in 0x20..0x7e)
                out.append(byte.toChar())
            }
            error("Image search response headers exceeded their bound")
        }
        val status = STATUS.matchEntire(line())?.groupValues?.get(1)?.toInt()
            ?: error("Image search response was malformed")
        var location: String? = null
        while (true) {
            val header = line()
            if (header.isEmpty()) return Response(status, location)
            if (header.substringBefore(':').equals("location", ignoreCase = true)) {
                check(location == null)
                location = header.substringAfter(':').trim()
            }
        }
    }

    private fun redirect(base: URI, location: String?): URI? {
        if (location.isNullOrBlank() || location.length > 2048 || location.any { it !in '!'..'~' || it == '\\' }) return null
        val target = runCatching { base.resolve(URI(location)).toASCIIString() }.getOrNull()
        return ProvenanceAddresses.document(target)
    }

    private fun closeSocket(socket: Socket?) {
        runCatching { socket?.close() }
    }

    private companion object {
        val LENS_UPLOAD = URI("https://lens.google.com/v3/upload")
        val STATUS = Regex("HTTP/1\\.[01] ([1-5][0-9]{2})(?: .*)?")
        const val NETWORK_TIMEOUT_MS = 7_000

        fun publicAddresses(host: String): List<InetAddress> {
            val addresses = InetAddress.getAllByName(host).toList()
            check(addresses.isNotEmpty() && addresses.all { isPublic(it.address) })
            return addresses
        }

        fun isPublic(bytes: ByteArray): Boolean {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            val c = bytes[2].toInt() and 0xff
            if (bytes.size == 4) return a !in setOf(0, 10, 127) && a < 224 &&
                !(a == 100 && b in 64..127 || a == 169 && b == 254 || a == 172 && b in 16..31 ||
                    a == 192 && (b == 168 || b == 0 && c in setOf(0, 2) || b == 88 && c == 99) ||
                    a == 198 && (b in 18..19 || b == 51 && c == 100) || a == 203 && b == 0 && c == 113)
            val d = bytes[3].toInt() and 0xff
            return a in 0x20..0x3f && !(a == 0x20 && (b == 2 || b == 1 && (c <= 1 || c == 0x0d && d == 0xb8)))
        }

        fun isJpeg(bytes: ByteArray): Boolean = bytes.size in 4..ProvenanceRun.MAX_JPEG_BYTES &&
            bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
    }
}
