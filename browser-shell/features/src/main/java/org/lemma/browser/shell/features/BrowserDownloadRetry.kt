// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.net.Uri
import org.json.JSONObject
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.chrome.navigationDenial
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import java.io.FilterInputStream
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.UUID

internal class DownloadPolicyDenied : IOException("Download blocked by site rules")

/** Replays in the existing personal Gecko container, including its cookies and live blob URLs. */
internal object BrowserDownloadRetry {
    // Only the UI thread accesses requests for blob URLs in their originating browser sessions.
    private class BlobReplay(
        val responseAddress: String,
        val script: String,
        val cancelled: () -> Boolean,
        val respond: (WebResponse) -> Unit,
    ) {
        var issued = false
    }

    private val blobReplays = mutableMapOf<GeckoSession, BlobReplay>()
    private val replayFragment = "lemma-download-${UUID.randomUUID()}-"

    fun allowBlobReplay(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): Boolean {
        val replay = blobReplays[session] ?: return false
        if (replay.issued || !request.isDirectNavigation || request.uri != replay.script || replay.cancelled()) return false
        replay.issued = true
        return true
    }

    fun receiveBlobReplay(session: GeckoSession, response: WebResponse): Boolean {
        if (!response.uri.startsWith("blob:") ||
            !response.uri.substringAfter('#', "").startsWith(replayFragment)) return false
        val replay = blobReplays[session]
        if (replay != null && replay.issued && response.uri == replay.responseAddress) {
            blobReplays.remove(session)
            if (replay.cancelled()) response.body?.let(::discardBody) else replay.respond(response)
        } else {
            // A response from a superseded replay can arrive after Pause or Cancel.
            response.body?.let(::discardBody)
        }
        return true
    }

    fun open(context: Context, prior: DownloadRecord, sourceSession: (String) -> GeckoSession?,
        navigationRules: BrowserNavigationRules?,
        headers: Map<String, String> = emptyMap(),
        cancelled: () -> Boolean,
    ): DownloadResponse {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (cancelled()) throw DownloadCancelled()
        val address = prior.retryAddress?.let(::retryDownloadAddress) ?: throw IOException("Download source unavailable")
        val ui = Handler(Looper.getMainLooper())
        val cleanup = AtomicReference<(() -> Unit)?>(null)
        val abandoned = AtomicBoolean()
        val delivered = AtomicBoolean()
        val response = LinkedBlockingQueue<Result<DownloadResponse>>(1)
        fun requireAllowed(value: String) {
            val target = geckoWebAddress(value)?.toASCIIString()?.let(::downloadPageAddress)
                ?: throw IOException("Invalid download source")
            if (navigationRules == null ||
                navigationDenial(navigationRules, target, context.getString(R.string.browser_rule_unavailable)) != null) {
                throw DownloadPolicyDenied()
            }
        }
        fun closeRequest() { ui.post { cleanup.getAndSet(null)?.invoke() } }
        fun complete(result: Result<DownloadResponse>) {
            if (abandoned.get() || !delivered.compareAndSet(false, true)) {
                result.getOrNull()?.body?.let(::discardBody)
                return
            }
            response.offer(result)
            // Cancellation may win between the first check and offering the response.
            if (abandoned.get()) response.poll()?.getOrNull()?.body?.let(::discardBody)
            if (result.isFailure) closeRequest()
        }
        ui.post {
            if (abandoned.get() || cancelled()) {
                complete(Result.failure(IOException("The browser is unavailable")))
                return@post
            }
            try {
                val source = sourceSession(address)?.takeIf { it.isOpen && !it.settings.usePrivateMode }
                if (address.startsWith("blob:")) {
                    if (source == null || !source.settings.allowJavascript) {
                        throw IOException("The source page is unavailable")
                    }
                    if (source in blobReplays) throw IOException("Another download is starting on this page")
                    val origin = checkNotNull(downloadOrigin(address))
                    // Gecko disregards the fragment for blob lookup. The response URI keeps the
                    // attempt identity so a cancelled request cannot satisfy a later retry.
                    val target = address.substringBefore('#') + "#" + replayFragment + UUID.randomUUID()
                    // Keep the original document's storage partition by clicking a detached anchor.
                    val code = """
                        void (function () {
                            const port = location.port || (location.protocol === "https:" ? "443" : "80");
                            const here = location.protocol + "//" + location.hostname + ":" + port;
                            if (here !== ${JSONObject.quote(origin)}) return;
                            const link = document.createElement("a");
                            link.href = ${JSONObject.quote(target)};
                            link.download = ${JSONObject.quote(prior.name)};
                            link.click();
                        })()
                    """.trimIndent()
                    val replay = BlobReplay(target, "javascript:" + Uri.encode(code), cancelled) { external ->
                        val body = external.body
                        val result: Result<DownloadResponse> = if (body == null) Result.failure(IOException("No download body"))
                            else runCatching { retryDownloadResponse(external, prior, body) }
                        if (result.isFailure && body != null) discardBody(body)
                        complete(result)
                    }
                    blobReplays[source] = replay
                    cleanup.set { blobReplays.remove(source, replay) }
                    source.loadUri(replay.script)
                    return@post
                }

                requireAllowed(address)
                var inheriting = false
                var issued = false
                var committed = "about:blank"
                var target = address
                var script: String? = null
                val blank = "about:blank?lemma-download=${UUID.randomUUID()}"
                val ranged = headers.isNotEmpty()
                var retrySession: GeckoSession? = null
                fun inherit(origin: GeckoSession) {
                    inheriting = true
                    checkNotNull(retrySession).load(GeckoSession.Loader().uri(blank).referrer(origin))
                }
                val retryPage = ProfileManager(context).openPersonal(context.applicationContext, "about:blank", object : BrowserPage.Events {
                    private var targetStarted = false
                    override fun onTitle(title: String) = Unit

                    override fun onPageStart(location: String) {
                        if (retryDownloadAddress(location) != null) targetStarted = true
                    }

                    override fun onLocation(location: String) { committed = location }

                    override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                        if (request.uri == "about:blank" || request.uri == blank || (issued && request.uri == script)) {
                            return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                        }
                        try {
                            requireAllowed(request.uri)
                        } catch (error: IOException) {
                            complete(Result.failure(error))
                            return GeckoResult.fromValue(AllowOrDeny.DENY)
                        }
                        // A validator belongs to the requested resource and must not follow a redirect.
                        if (ranged && request.isRedirect) {
                            complete(Result.failure(IOException("The range request was redirected")))
                            return GeckoResult.fromValue(AllowOrDeny.DENY)
                        }
                        return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                    }

                    override fun onExternalResponse(external: WebResponse): Boolean {
                        val body = external.body
                        if (ranged && (external.redirected || downloadAddress(external.uri) != address)) {
                            body?.let(::discardBody)
                            complete(Result.failure(IOException("The range response came from another resource")))
                            return true
                        }
                        if (body == null) {
                            complete(Result.failure(IOException("No download body")))
                            return true
                        }
                        val closed = AtomicBoolean()
                        val keptBody = object : FilterInputStream(body) {
                            override fun close() {
                                if (!closed.compareAndSet(false, true)) return
                                try { super.close() } finally { closeRequest() }
                            }
                        }
                        val result = runCatching { retryDownloadResponse(external, prior, keptBody) }
                        if (result.isFailure) discardBody(keptBody)
                        complete(result)
                        return true
                    }

                    override fun onPageStop(success: Boolean) {
                        if (ranged && success && targetStarted && !delivered.get()) {
                            complete(Result.failure(IOException("No download body was delivered for the range request")))
                            return
                        }
                        if (!success || delivered.get() || issued) return
                        if (inheriting && committed == blank) {
                            try {
                                requireAllowed(target)
                            } catch (error: IOException) {
                                complete(Result.failure(error))
                                return
                            }
                            // Only our clean inherited document runs code; the fetched resource never does.
                            val body = "void (function(){const target=${JSONObject.quote(target)};" +
                                "if(document.URL!==${JSONObject.quote(blank)}||self.origin!==new URL(target).origin)return;" +
                                "const link=document.createElement('a');link.href=target;" +
                                "link.download=${JSONObject.quote(prior.name)};document.body.appendChild(link);link.click();link.remove();})()"
                            script = "javascript:" + Uri.encode(body)
                            issued = true
                            checkNotNull(retrySession).settings.allowJavascript = true
                            checkNotNull(retrySession).loadUri(checkNotNull(script))
                        } else if (!inheriting && targetStarted) {
                            val resolved = downloadAddress(committed)
                            if (resolved == null) complete(Result.failure(IOException("Invalid download source")))
                            else { target = resolved; inherit(checkNotNull(retrySession)) }
                        }
                    }
                })
                cleanup.set(retryPage::close)
                val session = checkNotNull((retryPage.view as GeckoView).session)
                retrySession = session
                session.settings.allowJavascript = false
                if (ranged) {
                    val loader = GeckoSession.Loader().uri(address)
                        .additionalHeaders(headers)
                        .headerFilter(GeckoSession.HEADER_FILTER_UNRESTRICTED_UNSAFE)
                        .flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
                    if (source != null) loader.referrer(source)
                    session.load(loader)
                } else if (source != null) inherit(source)
                else session.load(GeckoSession.Loader().uri(address).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE))
            } catch (error: Exception) {
                complete(Result.failure(error))
            }
        }
        var handedOff = false
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (System.nanoTime() < deadline) {
                if (cancelled()) throw DownloadCancelled()
                val next = response.poll(100, TimeUnit.MILLISECONDS) ?: continue
                val result = next.getOrThrow()
                if (cancelled()) {
                    discardBody(result.body)
                    throw DownloadCancelled()
                }
                handedOff = true
                return result
            }
            throw IOException("Download retry timed out")
        } finally {
            if (!handedOff) {
                abandoned.set(true)
                response.poll()?.getOrNull()?.body?.let(::discardBody)
                closeRequest()
            }
        }
    }
}
