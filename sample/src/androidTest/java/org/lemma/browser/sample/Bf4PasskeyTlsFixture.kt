// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509KeyManager
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

/** Serve only registered synthetic trap pages and record their writes on an HTTPS loopback origin. */
internal class Bf4PasskeyTlsFixture : AutoCloseable {
    data class Receipt(val method: String, val contentType: String, val body: String)

    private val certificateId = UUID.randomUUID()
    private val alias = "bf4-passkey-$certificateId"
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val certificate: X509Certificate
    private val listener: ServerSocket

    init {
        try {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setCertificateSubject(X500Principal("CN=$HOST"))
                // NSS identifies a certificate by issuer and serial across Gecko sessions.
                .setCertificateSerialNumber(certificateId.toString().replace("-", "").toBigInteger(16))
                // Android 35 Conscrypt signs its already-hashed TLS transcript with NONEwithECDSA.
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .build())
            val key = generator.generateKeyPair().private
            certificate = keyStore.getCertificate(alias) as X509Certificate
            listener = SSLContext.getInstance("TLS").apply {
                init(arrayOf(fixtureKeyManager(key)), null, null)
            }.serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        } catch (failure: Exception) {
            runCatching { keyStore.deleteEntry(alias) }
            throw failure
        }
    }

    val origin: URI = URI("https://$HOST:${listener.localPort}")
    fun certificateEncoding(): ByteArray = certificate.encoded.copyOf()
    private val pages = ConcurrentHashMap<String, URI>()
    private val writes = ConcurrentHashMap<String, CopyOnWriteArrayList<Receipt>>()
    private val stages = ConcurrentHashMap<String, AtomicInteger>()
    private val error = AtomicReference<String?>()
    @Volatile private var client: Socket? = null

    private val worker = thread(name = "BF4 passkey HTTPS fixture", isDaemon = true) {
        while (!listener.isClosed) {
            try {
                (listener.accept() as SSLSocket).use { connection ->
                    client = connection
                    mark("accepted")
                    connection.soTimeout = 5_000
                    connection.startHandshake()
                    mark("tls-established")
                    connection.soTimeout = 2_000
                    serve(connection)
                }
            } catch (failure: SSLException) {
                mark("tls-failed-${tlsFailure(failure)}")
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

    /** Diagnose platform TLS signing failures before opening the Gecko navigation. */
    fun verifyHandshake() {
        try {
            val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry(alias, certificate)
            }
            val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
            val factory = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }.socketFactory
            (factory.createSocket() as SSLSocket).use { probe ->
                probe.connect(InetSocketAddress(listener.inetAddress, listener.localPort), 5_000)
                probe.soTimeout = 5_000
                probe.startHandshake()
                check(probe.session.peerCertificates.single().encoded.contentEquals(certificate.encoded))
            }
            mark("pinned-probe-established")
        } catch (failure: Exception) {
            val reason = if (failure is SSLException) tlsFailure(failure) else failure.javaClass.simpleName
            error("Passkey fixture TLS probe failed ($reason): ${diagnostics()}")
        }
    }

    private fun fixtureKeyManager(key: PrivateKey) = object : X509KeyManager {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            chooseServerAlias(keyType, issuers, null)?.let { arrayOf(it) }
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) =
            alias.takeIf { keyType == KeyProperties.KEY_ALGORITHM_EC }
        override fun getCertificateChain(selected: String?): Array<X509Certificate>? =
            certificate.takeIf { selected == alias }?.let { arrayOf(it) }
        override fun getPrivateKey(selected: String?) = key.takeIf { selected == alias }
    }

    private fun tlsFailure(failure: SSLException): String {
        val causes = generateSequence<Throwable>(failure) { it.cause }.take(6)
            .joinToString(" ") { it.message.orEmpty().lowercase() }
        return when {
            listOf("unknown ca", "bad certificate", "certificate unknown", "certificate verify").any(causes::contains) ->
                "certificate-rejected"
            listOf("private key", "signature", "keystore").any(causes::contains) -> "signing"
            listOf("no shared cipher", "handshake failure", "protocol version").any(causes::contains) -> "negotiation"
            else -> "other"
        }
    }

    fun register(run: Bf4TrapCatalogue.Run): Pair<URI, URI> {
        val fixture = run.page()
        val page = registerPage(fixture)
        val endpoint = origin.resolve(run.endpoint.target())
        check(writes.putIfAbsent(endpoint.target(), CopyOnWriteArrayList()) == null)
        return page to endpoint
    }

    fun registerPage(fixture: URI): URI {
        require(fixture.scheme == "http" && fixture.host == "127.0.0.1" && fixture.rawUserInfo == null && fixture.rawFragment == null)
        val page = origin.resolve(fixture.target())
        check(page.host == origin.host && page.port == origin.port && pages.putIfAbsent(page.target(), fixture) == null)
        return page
    }

    fun registerMediaResource(path: String): URI {
        require(Regex("b36/[a-z0-9-]+[.][a-z0-9]+").matches(path))
        val upstream = URI("http://127.0.0.1:8765/$path")
        val resource = origin.resolve(upstream.rawPath)
        check(pages.putIfAbsent(resource.target(), upstream) == null)
        return resource
    }

    fun receipts(endpoint: URI): List<Receipt> {
        check(error.get() == null) { "Passkey fixture server failed: ${diagnostics()}" }
        return writes.getValue(endpoint.target()).toList()
    }

    fun diagnostics(): String = "${stages.toSortedMap()} failure=${error.get()}"

    private fun mark(stage: String) {
        stages.computeIfAbsent(stage) { AtomicInteger() }.incrementAndGet()
    }

    fun attachCertificate(session: GeckoSession, page: URI, expectedTitle: String, ready: CompletableFuture<Unit>) {
        val navigation = checkNotNull(session.navigationDelegate)
        val progress = checkNotNull(session.progressDelegate)
        val content = checkNotNull(session.contentDelegate)
        val exactPage = page.toASCIIString()
        var offered = false
        var exactLocation = false
        var loadSucceeded = false
        var titleMatches = false
        fun reportReady() {
            if (exactLocation && loadSucceeded && titleMatches && ready.complete(Unit)) mark("trap-loaded")
        }
        // Forward GeckoView's Java default callbacks that the owned tab implements.
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                navigation.onLocationChange(session, url, perms, hasUserGesture)
                exactLocation = url == exactPage
                mark(if (exactLocation) "location-exact" else "location-other")
                reportReady()
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? = navigation.onLoadRequest(session, request)

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? =
                navigation.onNewSession(session, uri)

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                if (uri == exactPage) mark("load-error-${error.category}-${error.code}")
                if (offered || uri != exactPage || error.code != WebRequestError.ERROR_SECURITY_BAD_CERT) {
                    return navigation.onLoadError(session, uri, error)
                }
                offered = true
                mark("test-certificate-error-page")
                // GeckoView exposes the failed certificate only to the error document, which is test-owned here.
                val encodedCertificate = Base64.getEncoder().encodeToString(certificate.encoded)
                val html = """<!doctype html><script>
                    const failed = document.getFailedCertSecurityInfo();
                    if (failed?.errorIsOverridable && failed.certChainStrings[0] === "$encodedCertificate") {
                      document.addCertException(true).then(() => location.reload());
                    }
                    </script>""".trimIndent()
                return GeckoResult.fromValue("data:text/html;base64," +
                    Base64.getEncoder().encodeToString(html.toByteArray(Charsets.UTF_8)))
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                progress.onPageStart(session, url)
                loadSucceeded = false
                titleMatches = false
                mark(if (url == exactPage) "page-start-exact" else "page-start-other")
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                progress.onPageStop(session, success)
                loadSucceeded = success
                mark(if (success) "page-stop-success" else "page-stop-failed")
                reportReady()
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                content.onTitleChange(session, title)
                titleMatches = title == expectedTitle
                mark(if (titleMatches) "title-exact" else "title-other")
                reportReady()
            }

            override fun onCloseRequest(session: GeckoSession) = content.onCloseRequest(session)

            override fun onCrash(session: GeckoSession) = content.onCrash(session)

            override fun onKill(session: GeckoSession) = content.onKill(session)

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) =
                content.onExternalResponse(session, response)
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
                val csp = upstream.getHeaderField("Content-Security-Policy")?.let { "Content-Security-Policy: $it\r\n" }.orEmpty()
                val responseHeaders = "Content-Type: ${upstream.contentType}\r\nCache-Control: no-store\r\n$csp"
                if (target.startsWith("/b36/") && target.endsWith(".mp4")) {
                    respondMedia(connection, body, responseHeaders, headers["range"])
                } else respond(connection, "200 OK", body, responseHeaders)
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

    private fun respondMedia(connection: Socket, body: ByteArray, headers: String, range: String?) {
        val advertised = headers + "Accept-Ranges: bytes\r\n"
        if (range == null) {
            respond(connection, "200 OK", body, advertised)
            return
        }
        val match = Regex("bytes=([0-9]+)-([0-9]*)").matchEntire(range)
        val start = match?.groupValues?.get(1)?.toIntOrNull()
        val end = minOf(match?.groupValues?.get(2)?.toIntOrNull() ?: body.lastIndex, body.lastIndex)
        if (start == null || start !in 0..end) {
            respond(connection, "416 Range Not Satisfiable", headers = advertised + "Content-Range: bytes */${body.size}\r\n")
        } else respond(connection, "206 Partial Content", body.copyOfRange(start, end + 1),
            advertised + "Content-Range: bytes $start-$end/${body.size}\r\n")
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
