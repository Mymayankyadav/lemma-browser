// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineDp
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
    private val watch: () -> Boolean,
    private val match: (String) -> String?,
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
    private var requested = false
    private var pen: View? = null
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
        if (!loaded || requested || !permitted(address)) return
        val current = address
        val source = reader ?: return
        requested = source.readGroup(current) { words, signIn, id ->
            main.post {
                if (closed || address != current || !permitted(current)) return@post
                val result = Runnable { if (!closed && address == current && permitted(current)) complete(words, signIn) }
                val literal = if (watch() && !signIn && words != null) match(words) else null
                if (literal == null) return@post result.run()
                // A missing measurement must never make a successfully read page look unavailable.
                main.postDelayed(result, 300)
                if (!source.groupLine(current, id, literal) { bounds ->
                        if (bounds != null && !closed && address == current && permitted(current) && watch()) {
                            main.removeCallbacks(result)
                            underline(bounds)
                            main.postDelayed(result, 1_200)
                        }
                    }) {
                    main.removeCallbacks(result)
                    result.run()
                }
            }
        }
    }

    private fun underline(bounds: List<Float>) {
        val line = object : View(frame.context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
            }
            override fun onDraw(canvas: Canvas) {
                val margin = context.lineDp(6)
                val left = bounds[0] * width - margin
                val right = bounds[1] * width + margin
                val y = bounds[2] * height + margin
                val path = Path().apply {
                    moveTo(left, y)
                    cubicTo(left + (right - left) / 3, y + margin, right - (right - left) / 3, y - margin, right, y)
                }
                paint.strokeWidth = context.lineDp(10).toFloat()
                paint.color = LineFill.bar.of(context)
                canvas.drawPath(path, paint)
                paint.strokeWidth = context.lineDp(5).toFloat()
                paint.color = LineWords.gold.of(context)
                canvas.drawPath(path, paint)
            }
        }
        pen = line
        frame.addView(line, 1, FrameLayout.LayoutParams(-1, -1))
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
        main.removeCallbacksAndMessages(null)
        pen?.let(frame::removeView)
        pen = null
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
