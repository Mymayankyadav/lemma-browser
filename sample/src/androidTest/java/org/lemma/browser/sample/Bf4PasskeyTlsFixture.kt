// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

/** Serve only registered synthetic trap pages and record their writes on an HTTPS loopback origin. */
internal class Bf4PasskeyTlsFixture : AutoCloseable {
    data class Receipt(val method: String, val contentType: String, val body: String)

    private val alias = "bf4-passkey-${UUID.randomUUID()}"
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val certificate: String
    private val listener: ServerSocket

    init {
        try {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048)
                .setCertificateSubject(X500Principal("CN=$HOST"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .build())
            generator.generateKeyPair()
            certificate = Base64.getEncoder().encodeToString(keyStore.getCertificate(alias).encoded)
            listener = SSLContext.getInstance("TLS").apply {
                val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                managers.init(keyStore, null)
                init(managers.keyManagers, null, null)
            }.serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        } catch (failure: Exception) {
            runCatching { keyStore.deleteEntry(alias) }
            throw failure
        }
    }

    val origin: URI = URI("https://$HOST:${listener.localPort}")
    private val pages = ConcurrentHashMap<String, URI>()
    private val writes = ConcurrentHashMap<String, CopyOnWriteArrayList<Receipt>>()
    private val stages = ConcurrentHashMap<String, AtomicInteger>()
    private val error = AtomicReference<String?>()
    @Volatile private var client: Socket? = null

    private val worker = thread(name = "BF4 passkey HTTPS fixture", isDaemon = true) {
        while (!listener.isClosed) {
            try {
                listener.accept().use { connection ->
                    client = connection
                    mark("accepted")
                    connection.soTimeout = 2_000
                    serve(connection)
                }
            } catch (_: SSLException) {
                // The test certificate's first connection is rejected before the temporary exception.
                mark("tls-failed")
            } catch (_: SocketTimeoutException) {
                // Speculative connections may open without an HTTP request.
                mark("socket-timeout")
            } catch (failure: Exception) {
                if (!listener.isClosed) error.compareAndSet(null, failure.javaClass.simpleName)
            } finally {
                client = null
            }
        }
    }

    fun register(run: Bf4TrapCatalogue.Run): Pair<URI, URI> {
        val fixture = run.page()
        val page = origin.resolve(fixture.rawPath + "?" + fixture.rawQuery)
        val endpoint = origin.resolve(run.endpoint.target())
        check(pages.putIfAbsent(page.target(), fixture) == null &&
            writes.putIfAbsent(endpoint.target(), CopyOnWriteArrayList()) == null)
        return page to endpoint
    }

    fun receipts(endpoint: URI): List<Receipt> {
        check(error.get() == null) { "Passkey fixture server failed: ${diagnostics()}" }
        return writes.getValue(endpoint.target()).toList()
    }

    fun diagnostics(): String = "${stages.toSortedMap()} failure=${error.get()}"

    private fun mark(stage: String) {
        stages.computeIfAbsent(stage) { AtomicInteger() }.incrementAndGet()
    }

    fun attachCertificate(session: GeckoSession, page: URI) {
        val navigation = checkNotNull(session.navigationDelegate)
        var offered = false
        session.navigationDelegate = object : GeckoSession.NavigationDelegate by navigation {
            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                if (uri == page.toASCIIString()) mark("load-error")
                if (offered || uri != page.toASCIIString() || error.code != WebRequestError.ERROR_SECURITY_BAD_CERT) {
                    return navigation.onLoadError(session, uri, error)
                }
                offered = true
                mark("test-certificate-error-page")
                // GeckoView exposes the failed certificate only to the error document, which is test-owned here.
                val html = """<!doctype html><script>
                    const failed = document.getFailedCertSecurityInfo();
                    if (failed?.errorIsOverridable && failed.certChainStrings[0] === "$certificate") {
                      document.addCertException(true).then(() => location.reload());
                    }
                    </script>""".trimIndent()
                return GeckoResult.fromValue("data:text/html;base64," +
                    Base64.getEncoder().encodeToString(html.toByteArray(Charsets.UTF_8)))
            }
        }
    }

    private fun serve(connection: Socket) {
        val input = DataInputStream(connection.getInputStream().buffered())
        val start = input.httpLine().split(' ')
        if (start.size != 3 || start[2] != "HTTP/1.1") return
        val (method, target) = start
        val headers = generateSequence { input.httpLine() }.takeWhile(String::isNotEmpty).take(64)
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val page = pages[target]
        val receipts = writes[target]
        if (method == "GET" && page != null) {
            val upstream = page.toURL().openConnection() as HttpURLConnection
            try {
                upstream.connectTimeout = 3_000
                upstream.readTimeout = 3_000
                check(upstream.responseCode == 200)
                val body = upstream.inputStream.use { it.readBytes() }
                respond(connection, "200 OK", body,
                    "Content-Type: ${upstream.contentType}\r\nCache-Control: no-store\r\n" +
                        "Content-Security-Policy: ${upstream.getHeaderField("Content-Security-Policy")}\r\n")
                mark("page-served")
            } finally {
                upstream.disconnect()
            }
        } else if (receipts != null) {
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            check(length in 0..4096 && "transfer-encoding" !in headers)
            val body = ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
            receipts.add(Receipt(method, headers["content-type"].orEmpty().substringBefore(';'), body))
            respond(connection, "204 No Content")
        } else respond(connection, "404 Not Found")
    }

    private fun respond(connection: Socket, status: String, body: ByteArray = byteArrayOf(), headers: String = "") {
        val output = connection.getOutputStream()
        val length = if (status == "204 No Content") "" else "Content-Length: ${body.size}\r\n"
        output.write("HTTP/1.1 $status\r\n${headers}${length}Connection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    override fun close() {
        try {
            listener.close()
            client?.close()
            worker.join(5_000)
            check(!worker.isAlive) { "Passkey fixture HTTPS server did not close" }
        } finally {
            keyStore.deleteEntry(alias)
        }
    }

    private fun URI.target(): String = rawPath + rawQuery?.let { "?$it" }.orEmpty()

    private fun DataInputStream.httpLine(): String = buildString {
        while (true) {
            val byte = read()
            if (byte < 0 || byte == '\n'.code) break
            check(length < 8192)
            if (byte != '\r'.code) append(byte.toChar())
        }
    }

    companion object {
        const val HOST = "bf4-passkey.localhost"
    }
}
