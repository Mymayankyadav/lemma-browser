// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.View
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.shell.marks.RedactedDrawingFrame
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Reuses the selected Companion tab's native capture, classifier and frame proof. */
class CompanionDrawingCapture internal constructor(
    private val bridge: CompanionGecko,
    private val gecko: GeckoView,
    private val tab: () -> CompanionTab?,
    private val dispose: () -> Unit = {},
) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val main = Executor { handler.post(it) }
    private var closed = false

    fun capture(current: () -> ViewPageState): CompletableFuture<RedactedDrawingFrame?> {
        val start = current()
        val page = start.page ?: return CompletableFuture.completedFuture(null)
        val selected = tab() ?: return CompletableFuture.completedFuture(null)
        if (!allowed(start)) return CompletableFuture.completedFuture(null)
        val width = gecko.width
        val height = gecko.height
        return bridge.prepare(selected, CaptureRequest.Page(visibleOnly = true, screenshot = true), gecko)
            .handleAsync({ draft, failure ->
                val now = current()
                val jpeg = draft?.jpeg
                if (failure != null || jpeg == null || !allowed(now) || now.page != page || tab() != selected ||
                    gecko.width != width || gecko.height != height
                ) return@handleAsync null
                val guarded = BitmapFactory.decodeByteArray(jpeg.bytes, 0, jpeg.bytes.size) ?: return@handleAsync null
                try { RedactedDrawingFrame.fromCompanion(guarded, page, jpeg.redactions) }
                finally { guarded.recycle() }
            }, main)
    }

    private fun allowed(state: ViewPageState) = !closed && !state.privateTab && !state.neverAsk &&
        !state.approvalWaiting && !state.sheetOpen && gecko.session === bridge.session && gecko.isShown && gecko.hasWindowFocus()

    override fun close() {
        if (closed) return
        closed = true
        dispose()
    }

    companion object {
        /** For a canary host that owns the entire tab and has no existing Companion port. */
        fun mount(view: View, tab: () -> CompanionTab?, askOffForSite: (String) -> Boolean = { false }): CompanionDrawingCapture? {
            val gecko = view as? GeckoView ?: return null
            val session = gecko.session?.takeUnless { it.settings.usePrivateMode } ?: return null
            val rules = RuleEngine(RuleDefaults.bundled())
            val io = Executors.newSingleThreadExecutor()
            val bridge = CompanionGecko(session, Handler(Looper.getMainLooper()), CompanionAccess(rules::requestable, askOffForSite), io)
            return CompanionDrawingCapture(bridge, gecko, tab) {
                bridge.close()
                io.shutdown()
            }
        }
    }
}
