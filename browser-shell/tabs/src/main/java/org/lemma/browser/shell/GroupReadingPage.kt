// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.lemma.browser.core.GroupReadSession
import org.lemma.browser.shell.pagetools.ReaderSource
import org.lemma.browser.shell.pagetools.pageToolRuntime
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError

/** One temporary, non-interactive document. Never bind browser prompts, autofill or history to it. */
internal class GroupReadingPage(
    private val frame: FrameLayout,
    private val target: ReadingTarget,
    private val allowed: (String) -> Boolean,
    private val complete: (String?, Boolean) -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val drain = sessionPortDrain()
    private val gecko = GeckoView(frame.context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isFocusable = false
        isSaveEnabled = false
    }
    private var temporary: GroupReadSession? = null
    private var reader: ReaderSource? = null
    private var closed = false
    private var started = false
    private var loaded = false
    private var address = target.address

    private fun permitted(location: String): Boolean {
        if (closed || !target.personal || !allowed(location)) return false
        val original = webAddress(target.address) ?: return false
        val next = webAddress(location) ?: return false
        return next.scheme.equals(original.scheme, true) && next.host.equals(original.host, true) && next.port == original.port
    }

    private fun fail() {
        main.post { if (!closed) complete(null, false) }
    }

    private fun inspect() {
        if (!loaded || !permitted(address)) return
        val current = address
        reader?.readGroup(current) { words, signIn ->
            main.post { if (!closed && address == current && permitted(current)) complete(words, signIn) }
        }
    }

    fun start(): GroupReadingPage {
        check(permitted(address))
        try {
            val session = GroupReadSession(frame.context).also { temporary = it }.session
            // The transparent shield is always above Gecko, including in Watch mode.
            frame.addView(gecko, 0, FrameLayout.LayoutParams(-1, -1))
            gecko.setSession(session)
            session.setActive(true)
            val source = ReaderSource(session, checkNotNull(pageToolRuntime(session)), false, drain, { address }, ::inspect)
            reader = source
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                    GeckoResult<AllowOrDeny> {
                    val ok = permitted(request.uri) && (!started || request.isRedirect)
                    if (!ok) fail()
                    return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                }

                override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest) =
                    GeckoResult.fromValue(AllowOrDeny.DENY)

                override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                    fail()
                    return null
                }
            }
            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    if (!permitted(url) || loaded) { fail(); return }
                    started = true
                    address = url
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    if (closed || !started) return
                    if (!success || !permitted(address)) { fail(); return }
                    loaded = true
                    inspect()
                }
            }
            source.install().accept({
                if (permitted(target.address)) session.loadUri(target.address) else fail()
            }, { fail() })
            return this
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val context = temporary ?: return
        temporary = null
        val session = context.session
        try {
            session.stop()
            session.setActive(false)
            reader?.close()
            reader = null
            gecko.releaseSession()
        } finally {
            frame.removeView(gecko)
            drain.closeThen({}) { context.close() }
        }
    }
}
