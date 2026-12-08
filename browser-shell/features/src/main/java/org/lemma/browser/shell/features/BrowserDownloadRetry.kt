// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.os.Handler
import android.os.Looper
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

/** Replays in the existing personal Gecko container, including its cookies and live blob URLs. */
internal object BrowserDownloadRetry {
    fun open(activity: Activity, prior: DownloadRecord, cancelled: () -> Boolean): DownloadResponse {
        check(Looper.myLooper() != Looper.getMainLooper())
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
            if (result.isFailure) closePage()
        }
        ui.post {
            if (abandoned.get() || activity.isFinishing || activity.isDestroyed) {
                complete(Result.failure(IOException("The browser is unavailable")))
                return@post
            }
            try {
                val retryPage = ProfileManager(activity).openPersonal(activity, "about:blank", object : BrowserPage.Events {
                    private var targetStarted = false
                    override fun onTitle(title: String) = Unit

                    override fun onPageStart(location: String) {
                        if (retryDownloadAddress(location) != null) targetStarted = true
                    }

                    override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> =
                        GeckoResult.fromValue(if (retryDownloadAddress(request.uri) != null) AllowOrDeny.ALLOW else AllowOrDeny.DENY)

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
                        if (!success || !targetStarted) return
                        // An inline login/error page is not a replacement download.
                        ui.postDelayed({
                            if (!delivered.get()) complete(Result.failure(IOException("The source did not return a download")))
                        }, 500)
                    }
                })
                page.set(retryPage)
                val session = checkNotNull((retryPage.view as GeckoView).session)
                session.settings.allowJavascript = false
                session.load(GeckoSession.Loader().uri(address).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE))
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
