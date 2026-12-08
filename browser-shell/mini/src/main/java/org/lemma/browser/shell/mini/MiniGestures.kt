// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import kotlin.math.hypot

/** Gesture tracking uses screen coordinates because a dragged child is being relaid out. */
internal class MiniGestures(
    private val configuration: ViewConfiguration,
    start: (MiniGesture) -> Unit,
    private val move: (MiniGesture, MotionEvent, Float, Float) -> Unit,
    private val finish: (MiniGesture, MotionEvent, Float, Float) -> Unit,
    cancel: (MiniGesture) -> Unit,
) {
    private val session = MiniGestureSession(start, cancel)
    private var lastX = 0f
    private var lastY = 0f
    private var velocity: VelocityTracker? = null

    fun startTracking(gesture: MiniGesture?, event: MotionEvent) {
        reset()
        if (gesture == null) return
        session.track(gesture)
        lastX = event.rawX
        lastY = event.rawY
        if (gesture == MiniGesture.MOVE) {
            velocity = VelocityTracker.obtain()
            record(event)
        }
    }

    fun shouldIntercept(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_MOVE -> beginIfMoved(event)
        MotionEvent.ACTION_UP -> session.dragging.also { if (!it) reset() }
        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
            reset()
            false
        }
        else -> false
    }

    fun onTouch(event: MotionEvent): Boolean {
        val gesture = session.candidate ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (beginIfMoved(event)) {
                    record(event)
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY
                    move(gesture, event, dx, dy)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (session.dragging) {
                    record(event)
                    val tracker = velocity
                    tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    releaseVelocity()
                    session.finish { completed -> finish(completed, event, vx, vy) }
                } else reset()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    fun reset() {
        releaseVelocity()
        session.reset()
    }

    private fun releaseVelocity() {
        velocity?.recycle()
        velocity = null
    }

    private fun beginIfMoved(event: MotionEvent): Boolean {
        if (session.candidate == null) return false
        if (!session.dragging && hypot(event.rawX - lastX, event.rawY - lastY) > configuration.scaledTouchSlop) {
            session.begin()
        }
        return session.dragging
    }

    private fun record(event: MotionEvent) {
        val tracker = velocity ?: return
        val copy = MotionEvent.obtainNoHistory(event)
        copy.offsetLocation(event.rawX - event.x, event.rawY - event.y)
        tracker.addMovement(copy)
        copy.recycle()
    }
}
