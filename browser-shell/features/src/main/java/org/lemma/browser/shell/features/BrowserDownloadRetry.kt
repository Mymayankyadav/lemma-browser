// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.net.Uri
import org.json.JSONObject
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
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

/** Replays in the existing personal Gecko container, including its cookies and live blob URLs. */
internal object BrowserDownloadRetry {
    fun open(context: Context, prior: DownloadRecord, sourceSession: (String) -> GeckoSession?,
        cancelled: () -> Boolean,
    ): DownloadResponse {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (cancelled()) throw DownloadCancelled()
        val address = prior.retryAddress?.let(::retryDownloadAddress) ?: throw IOException("Download source unavailable")
        val ui = Handler(Looper.getMainLooper())
        val page = AtomicReference<BrowserPage?>()
        val abandoned = AtomicBoolean()
        val delivered = AtomicBoolean()
        val response = LinkedBlockingQueue<Result<DownloadResponse>>(1)
        fun closePage() { ui.post { page.getAndSet(null)?.close() } }
        fun complete(result: Result<DownloadResponse>) {
            if (abandoned.get() || !delivered.compareAndSet(false, true)) {
                result.getOrNull()?.body?.let(::discardBody)
                return
            }
            response.offer(result)
            // Cancellation may win between the first check and offering the response.
            if (abandoned.get()) response.poll()?.getOrNull()?.body?.let(::discardBody)
            if (result.isFailure) closePage()
        }
        ui.post {
            if (abandoned.get()) {
                complete(Result.failure(IOException("The browser is unavailable")))
                return@post
            }
            try {
                var inheriting = false
                var issued = false
                var committed = "about:blank"
                var target = address
                var script: String? = null
                val blank = "about:blank?lemma-download=${UUID.randomUUID()}"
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

                    override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> =
                        GeckoResult.fromValue(if (request.uri == "about:blank" || request.uri == blank ||
                            (issued && request.uri == script) || retryDownloadAddress(request.uri) != null)
                            AllowOrDeny.ALLOW else AllowOrDeny.DENY)

                    override fun onExternalResponse(external: WebResponse): Boolean {
                        val body = external.body
                        if (body == null) {
                            complete(Result.failure(IOException("No download body")))
                            return true
                        }
                        val closed = AtomicBoolean()
                        val keptBody = object : FilterInputStream(body) {
                            override fun close() {
                                if (!closed.compareAndSet(false, true)) return
                                try { super.close() } finally { closePage() }
                            }
                        }
                        val result = runCatching { retryDownloadResponse(external, prior, keptBody) }
                        if (result.isFailure) discardBody(keptBody)
                        complete(result)
                        return true
                    }

                    override fun onPageStop(success: Boolean) {
                        if (!success || delivered.get() || issued) return
                        if (inheriting && committed == blank) {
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
                            val resolved = retryDownloadAddress(committed)
                            if (resolved == null) complete(Result.failure(IOException("Invalid download source")))
                            else { target = resolved; inherit(checkNotNull(retrySession)) }
                        }
                    }
                })
                page.set(retryPage)
                val session = checkNotNull((retryPage.view as GeckoView).session)
                retrySession = session
                session.settings.allowJavascript = false
                val source = sourceSession(address)?.takeIf { it.isOpen }
                if (source != null) inherit(source)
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
                closePage()
            }
        }
    }
}
