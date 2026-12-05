// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.mozilla.geckoview.GeckoDisplay
import org.mozilla.geckoview.GeckoSession
import java.io.Closeable

/** A buffer queue owned by the fixture. Only Gecko draws into this off-screen surface. */
internal class B1OffscreenSurface private constructor(
    private val session: GeckoSession,
    private val initialTime: Long,
) : Closeable {
    companion object {
        private const val WIDTH = 320
        private const val HEIGHT = 240

        /** Acquire and register a display on the UI thread after releasing the GeckoView display. */
        fun attach(session: GeckoSession, initialTime: Long): B1OffscreenSurface {
            val target = B1OffscreenSurface(session, initialTime)
            try {
                val display = session.acquireDisplay()
                target.display = display
                display.surfaceChanged(GeckoDisplay.SurfaceInfo.Builder(target.reader.surface).size(WIDTH, HEIGHT).build())
                session.setActive(true)
                return target
            } catch (failure: Throwable) {
                try {
                    target.close()
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }
    }

    data class Frames(
        val delivered: Long = 0,
        val fixtureColored: Long = 0,
        val lastArrivalMs: Long? = null,
    )

    // Gecko's opaque EGL window produces RGBX buffers.
    private val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBX_8888, 3)
    private val thread = HandlerThread("B1 off-screen frames").apply { start() }
    private val lock = Any()
    private var frames = Frames()
    private var readFailure: RuntimeException? = null
    private var closed = false
    private var display: GeckoDisplay? = null

    init {
        reader.setOnImageAvailableListener({ readFrame() }, Handler(thread.looper))
    }

    fun <T> withFrames(capture: (Frames?) -> T): T = synchronized(lock) {
        readFailure?.let { throw IllegalStateException("B1 could not receive off-screen buffers", it) }
        capture(if (closed) null else frames)
    }

    private fun readFrame() = synchronized(lock) {
        if (closed || readFailure != null) return@synchronized
        try {
            reader.acquireNextImage()?.use { image ->
                val receivedAt = SystemClock.elapsedRealtime() - initialTime
                val fixtureColored = if (hasFixtureColor(image)) frames.fixtureColored + 1 else frames.fixtureColored
                frames = Frames(frames.delivered + 1, fixtureColored, receivedAt)
            }
        } catch (failure: RuntimeException) {
            readFailure = failure
        }
    }

    // The synthetic page alternates blue and orange. Inspect one pixel clear of the text.
    private fun hasFixtureColor(image: Image): Boolean {
        val plane = image.planes.singleOrNull() ?: return false
        val offset = (image.height - 8) * plane.rowStride + (image.width - 8) * plane.pixelStride
        val pixels = plane.buffer
        if (offset < 0 || offset + 2 >= pixels.limit()) return false
        val red = pixels.get(offset).toInt() and 0xff
        val green = pixels.get(offset + 1).toInt() and 0xff
        val blue = pixels.get(offset + 2).toInt() and 0xff
        val chromaMatches = red in 8..64 && blue in 192..248 || red in 192..248 && blue in 8..64
        return green in 96..160 && chromaMatches
    }

    /** Detach on the UI thread before closing the reader or giving GeckoView the session again. */
    override fun close() {
        val current = display
        display = null
        try {
            if (current != null) {
                try {
                    if (session.isOpen) current.surfaceDestroyed()
                } finally {
                    session.releaseDisplay(current)
                }
            }
        } finally {
            synchronized(lock) {
                if (!closed) {
                    closed = true
                    try {
                        reader.setOnImageAvailableListener(null, null)
                        reader.close()
                    } finally {
                        thread.quitSafely()
                    }
                }
            }
        }
    }

    fun awaitClosed(): Boolean {
        thread.join(2000)
        return synchronized(lock) { closed && !thread.isAlive }
    }
}
