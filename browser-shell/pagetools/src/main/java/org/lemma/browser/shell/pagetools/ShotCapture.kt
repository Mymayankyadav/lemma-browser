// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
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
    private val current: () -> Boolean,
    private val result: (Bitmap?, Int) -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val callback = Executor { main.post(it) }
    private val key = UUID.randomUUID().toString()
    private val peer = source.partPort
    private var plan: ShotPlan? = null
    private var combined: Bitmap? = null
    private var places = 0
    private var closed = false
    private val timeout = Runnable { fail() }

    fun start() {
        if (whole) move(0.0) else take(null)
    }

    private fun active() = !closed && current() && access.valid() && source.partPort === peer

    private fun deadline() {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, 10_000)
    }

    private fun move(y: Double) {
        if (!active() || peer == null) return fail()
        deadline()
        val queued = source.movePicture(peer, key, y) { values ->
            val position = ShotPosition(values.optDouble("top"), values.optDouble("height"),
                values.optDouble("full"), values.optDouble("header"), values.optDouble("footer"))
            if (active() && position.valid()) take(position) else fail()
        }
        if (!queued) fail()
    }

    private fun take(position: ShotPosition?) {
        if (!active()) return fail()
        deadline()
        access.capture(numbers).whenCompleteAsync({ frame, failure ->
            if (failure != null || frame == null || !active()) {
                frame?.image?.recycle()
                fail()
            } else if (position == null) {
                close()
                result(frame.image, frame.places.size)
            } else {
                val seam = runCatching { stitch(frame, position) }.getOrNull()
                frame.image.recycle()
                when {
                    seam == null -> fail()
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

    private fun fail() {
        if (closed) return
        close()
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
