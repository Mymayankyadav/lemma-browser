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

    fun capture(current: () -> ViewPageState, failureStage: (String) -> Unit): CompletableFuture<RedactedDrawingFrame?> {
        fun refused(stage: String): RedactedDrawingFrame? {
            failureStage(stage)
            return null
        }
        val start = current()
        val page = start.page ?: return CompletableFuture.completedFuture(refused("initial-geometry"))
        val selected = tab() ?: return CompletableFuture.completedFuture(refused("initial-tab"))
        if (!allowed(start)) return CompletableFuture.completedFuture(refused("initial-authority"))
        val document = bridge.drawingPage.documentVersion
        val width = gecko.width
        val height = gecko.height
        return bridge.drawingFrame(selected, gecko).thenComposeAsync({ frame ->
            if (closed || bridge.drawingPage.documentVersion != document || tab() != selected) {
                return@thenComposeAsync CompletableFuture.completedFuture(refused("document-changed"))
            }
            // B34 proved the bitmap. Repeat its geometry read before pairing it with the owner's
            // original label/element map, covering layout changes while Gecko encoded the JPEG.
            bridge.drawingPage.read(selected).thenApply { verified ->
                val now = current()
                if (verified == null) return@thenApply refused("geometry-read")
                if (!allowed(now) || tab() != selected || document != bridge.drawingPage.documentVersion)
                    return@thenApply refused("authority-changed")
                if (now.page != page || gecko.width != width || gecko.height != height)
                    return@thenApply refused("geometry-changed")
                val bytes = frame.jpeg.bytes
                val guarded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@thenApply refused("decode")
                try { RedactedDrawingFrame.fromCompanion(guarded, page, frame.masks, frame.label) ?: refused("drawing-masks") }
                finally { guarded.recycle() }
            }
        }, main).exceptionally { failure ->
            // Only the vetted capture stage is retained, never exception messages or page data.
            val stage = generateSequence(failure) { it.cause }.take(10)
                .filterIsInstance<CaptureRefused>().mapNotNull { it.stage }.lastOrNull()
            refused(stage ?: "frame")
        }
    }

    private fun allowed(state: ViewPageState) = !closed && !state.privateTab && !state.neverAsk &&
        !state.approvalWaiting && !state.sheetOpen && gecko.session === bridge.session && gecko.isShown && gecko.hasWindowFocus()

    override fun close() { closed = true }
}
