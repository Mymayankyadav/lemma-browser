// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import org.lemma.browser.shell.companion.CaptureRefused
import org.lemma.browser.shell.companion.PictureAccess
import org.lemma.browser.shell.companion.PictureFrame
import java.util.UUID
import java.util.concurrent.Executor
import kotlin.math.abs

/** Single owner gesture. Drop the entire result on page, view, session or geometry loss. */
internal class ShotCapture(
    private val access: PictureAccess,
    private val source: ReaderSource,
    private val whole: Boolean,
    private val numbers: Boolean,
    private val debug: Boolean,
    private val current: () -> Boolean,
    private val result: (Bitmap?, Int) -> Unit,
) : AutoCloseable {
    private enum class Refusal { PORT, MOVE, POSITION, STATE, FRAME, JOIN, TIMEOUT }

    private val main = Handler(Looper.getMainLooper())
    private val callback = Executor { main.post(it) }
    private val key = UUID.randomUUID().toString()
    private val peer = source.partPort
    private var plan: ShotPlan? = null
    private var combined: Bitmap? = null
    private var places = 0
    private var again = 0
    private var closed = false
    private val timeout = Runnable { fail(Refusal.TIMEOUT) }

    fun start() {
        if (whole) move(0.0) else take(null)
    }

    private fun active() = !closed && current() && access.valid() && source.partPort === peer

    private fun deadline() {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, 10_000)
    }

    private fun move(y: Double) {
        if (!active() || peer == null) return fail(Refusal.PORT)
        deadline()
        val queued = source.movePicture(peer, key, y) { values ->
            val maximum = when (val value = values.opt("maximum")) {
                null -> null
                is Number -> value.toDouble()
                else -> Double.NaN
            }
            val position = ShotPosition(values.optDouble("top"), values.optDouble("height"),
                values.optDouble("full"), values.optDouble("header"), values.optDouble("footer"), maximum)
            when {
                !active() -> fail(Refusal.STATE)
                !position.valid() -> fail(Refusal.POSITION)
                else -> take(position)
            }
        }
        if (!queued) fail(Refusal.MOVE)
    }

    private fun take(position: ShotPosition?, retry: Boolean = false) {
        if (!active()) return fail(Refusal.STATE)
        if (!retry) again = 0
        deadline()
        access.capture(numbers).whenCompleteAsync({ frame, failure ->
            if (frame == null && again < 2 && active() && stage(failure) == "transaction") {
                // The engine can paint once more after a scroll, for example when its scrollbar leaves.
                // That piece was refused whole and nothing of it is kept. Take the same piece again.
                again++
                take(position, true)
            } else if (failure != null || frame == null || !active()) {
                frame?.image?.recycle()
                fail(if (failure != null || frame == null) Refusal.FRAME else Refusal.STATE, failure)
            } else if (position == null) {
                close()
                result(frame.image, frame.places.size)
            } else {
                val seam = runCatching { stitch(frame, position) }.getOrNull()
                frame.image.recycle()
                when {
                    seam == null -> fail(Refusal.JOIN)
                    seam.next != null -> move(seam.next)
                    else -> {
                        val image = combined
                        combined = null
                        close()
                        result(image, places)
                    }
                }
            }
        }, callback)
    }

    private fun stitch(frame: PictureFrame, position: ShotPosition): ShotPlan.Join? {
        if (abs(frame.top - position.top) > .001 || abs(frame.height - position.height) > .001) return null
        val source = frame.image
        val layout = plan ?: ShotPlan(position, source.width, source.height).also {
            plan = it
            combined = Bitmap.createBitmap(it.width, it.total, Bitmap.Config.ARGB_8888)
        }
        val seam = layout.join(position, source.width, source.height) ?: return null
        val piece = Rect(0, seam.begin, source.width, seam.end)
        val target = Rect(0, seam.destination, source.width, seam.destination + piece.height())
        Canvas(checkNotNull(combined)).drawBitmap(source, piece, target, null)
        places += seam.count(frame.places, source.height / frame.height)
        return seam
    }

    private fun stage(failure: Throwable?) = generateSequence(failure) { it.cause }.take(10)
        .filterIsInstance<CaptureRefused>().mapNotNull { it.stage }.lastOrNull()

    private fun fail(reason: Refusal, failure: Throwable? = null) {
        if (closed) return
        close()
        if (debug) {
            // As in area capture, allow only fixed categories. Never log the exception or page data.
            val category = when (val stage = stage(failure)) {
                "document", "cover-unavailable", "plan", "viewport", "node-limit", "cover-insert",
                "event", "layout", "mutated", "timeout", "paint-pending", "seal", "transaction", "retired",
                "capture-error", "begin", "end", "mask-coverage", "not-ready", "too-large" -> stage
                else -> reason.name
            }
            android.util.Log.w("B69", "Page picture refused at $category")
        }
        result(null, 0)
    }

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        if (whole && peer != null) source.movePicture(peer, key, null)
        combined?.recycle()
        combined = null
    }
}
