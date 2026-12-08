// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import kotlin.math.hypot

internal enum class MiniGesture { MOVE, RESIZE, DIVIDER }

/** Gesture tracking uses screen coordinates because a dragged child is being relaid out. */
internal class MiniGestures(
    private val configuration: ViewConfiguration,
    private val start: (MiniGesture) -> Unit,
    private val move: (MiniGesture, MotionEvent, Float, Float) -> Unit,
    private val finish: (MiniGesture, MotionEvent, Float, Float) -> Unit,
    private val cancel: (MiniGesture) -> Unit,
) {
    private var candidate: MiniGesture? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var velocity: VelocityTracker? = null

    fun startTracking(gesture: MiniGesture?, event: MotionEvent) {
        reset()
        if (gesture == null) return
        candidate = gesture
        lastX = event.rawX
        lastY = event.rawY
        if (gesture == MiniGesture.MOVE) {
            velocity = VelocityTracker.obtain()
            record(event)
        }
    }

    fun shouldIntercept(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_MOVE -> beginIfMoved(event)
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
            reset()
            false
        }
        else -> false
    }

    fun onTouch(event: MotionEvent): Boolean {
        val gesture = candidate ?: return false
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
                if (dragging) {
                    record(event)
                    val tracker = velocity
                    tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    reset()
                    finish(gesture, event, vx, vy)
                } else reset()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    fun reset() {
        val before = candidate.takeIf { dragging }
        candidate = null
        dragging = false
        velocity?.recycle()
        velocity = null
        before?.let(cancel)
    }

    private fun beginIfMoved(event: MotionEvent): Boolean {
        val gesture = candidate ?: return false
        if (!dragging && hypot(event.rawX - lastX, event.rawY - lastY) > configuration.scaledTouchSlop) {
            dragging = true
            start(gesture)
        }
        return dragging
    }

    private fun record(event: MotionEvent) {
        val tracker = velocity ?: return
        val copy = MotionEvent.obtainNoHistory(event)
        copy.offsetLocation(event.rawX - event.x, event.rawY - event.y)
        tracker.addMovement(copy)
        copy.recycle()
    }
}
