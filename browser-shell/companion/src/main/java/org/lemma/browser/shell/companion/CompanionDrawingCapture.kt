// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.shell.marks.RedactedDrawingFrame
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Uses the mounted Companion's authenticated page map, compositor proof and pre-encode redaction. */
internal class CompanionDrawingCapture(
    private val bridge: CompanionGecko,
    private val gecko: GeckoView,
    private val tab: () -> CompanionTab?,
) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val main = Executor { handler.post(it) }
    private var closed = false

    fun capture(current: () -> ViewPageState): CompletableFuture<RedactedDrawingFrame?> {
        val start = current()
        val page = start.page ?: return CompletableFuture.completedFuture(null)
        val selected = tab() ?: return CompletableFuture.completedFuture(null)
        if (!allowed(start)) return CompletableFuture.completedFuture(null)
        val document = bridge.drawingPage.documentVersion
        val width = gecko.width
        val height = gecko.height
        return bridge.drawingFrame(selected, gecko).thenComposeAsync({ frame ->
            if (closed || bridge.drawingPage.documentVersion != document || tab() != selected) {
                return@thenComposeAsync CompletableFuture.completedFuture(null)
            }
            // B34 proved the bitmap. Repeat its geometry read before pairing it with the owner's
            // original label/element map, covering layout changes while Gecko encoded the JPEG.
            bridge.drawingPage.read(selected).thenApply { verified ->
                val now = current()
                if (verified == null || !allowed(now) || now.page != page || tab() != selected ||
                    document != bridge.drawingPage.documentVersion || gecko.width != width || gecko.height != height
                ) return@thenApply null
                val bytes = frame.jpeg.bytes
                val guarded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@thenApply null
                try { RedactedDrawingFrame.fromCompanion(guarded, page, frame.masks, frame.label) }
                finally { guarded.recycle() }
            }
        }, main).exceptionally { null }
    }

    private fun allowed(state: ViewPageState) = !closed && !state.privateTab && !state.neverAsk &&
        !state.approvalWaiting && !state.sheetOpen && gecko.session === bridge.session && gecko.isShown && gecko.hasWindowFocus()

    override fun close() { closed = true }
}
