// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineWords
import kotlin.math.abs
import kotlin.math.hypot

/** A FrameLayout overlay for reading, with ordinary Gecko touch dispatch as the fallback. */
internal class FrameTouch(
    private val frame: GeckoPageFrame,
    private val send: (MotionEvent) -> Boolean,
) {
    private class Touch(val target: LinePageGestures.Target, val x: Float, val y: Float, val top: Boolean) {
        var span = 0f
        var classified: Boolean? = null
        var intercepted = false
        var finished = false
        var pull = 0f
        var size = target.textSize
    }

    private val density = frame.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(frame.context).scaledTouchSlop
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private var active: Touch? = null
    private val deferred = mutableListOf<MotionEvent>()
    private val timeout = Runnable { native() }

    private fun flush() {
        frame.removeCallbacks(timeout)
        val pending = deferred.toList()
        deferred.clear()
        pending.forEach { event ->
            try { send(event) } finally { event.recycle() }
        }
    }

    private fun native() {
        active = null
        flush()
        frame.invalidate()
    }

    private fun dropPending() {
        frame.removeCallbacks(timeout)
        deferred.forEach(MotionEvent::recycle)
        deferred.clear()
    }

    fun reset() {
        active = null
        dropPending()
        frame.invalidate()
    }

    private fun span(event: MotionEvent): Float = hypot(event.getX(1) - event.x, event.getY(1) - event.y)

    private fun classify(touch: Touch, event: MotionEvent) {
        val count = event.pointerCount
        touch.classified = null
        val points = FloatArray(count * 2) { index ->
            if (index % 2 == 0) event.getX(index / 2) / frame.width else event.getY(index / 2) / frame.height
        }
        val started = touch.target.classify(points) { allowed ->
            if (active === touch && (touch.span == 0f) == (count == 1)) {
                touch.classified = allowed
                if ((!allowed && count == 2) || !touch.target.current()) native()
                else if (count == 2) {
                    frame.removeCallbacks(timeout)
                    val events = deferred.toList()
                    deferred.clear()
                    events.forEach { move -> try { dispatch(move) } finally { move.recycle() } }
                }
            }
        }
        if (!started) {
            if (count == 2) native()
            else touch.classified = false
        } else if (count == 2 && touch.classified == null) {
            // Do not let slow or absent content block native pinch gestures.
            frame.postDelayed(timeout, 64L)
        }
    }

    fun start(event: MotionEvent, target: LinePageGestures.Target?) {
        reset()
        if (target != null && event.pointerCount == 1 && frame.width > 0 && frame.height > 0) {
            val touch = Touch(target, event.x, event.y, target.atTop())
            active = touch
            if (touch.top) classify(touch, event)
        }
    }

    fun dispatch(event: MotionEvent): Boolean {
        val touch = active ?: return send(event)
        val action = event.actionMasked
        if (touch.finished || action == MotionEvent.ACTION_CANCEL || event.pointerCount > 2 ||
            !touch.target.current()) {
            if (touch.intercepted) {
                touch.finished = true
                if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) reset()
                frame.invalidate()
                return true
            }
            native()
            return send(event)
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (touch.intercepted) {
                touch.finished = true
                frame.invalidate()
                return true
            }
            touch.span = span(event)
            classify(touch, event)
            return send(event)
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (event.pointerCount == 2 && touch.span > 0) {
                if (touch.classified == null && deferred.size < 12) {
                    deferred += MotionEvent.obtain(event)
                    return true
                }
                if (touch.classified != true) {
                    native()
                    return send(event)
                }
                val current = span(event)
                touch.size = LinePageGestures.size(touch.target.textSize, touch.span, current)
                if (!touch.intercepted && abs(current - touch.span) > slop) intercept(touch, event)
            } else if (touch.top && touch.classified == true && touch.span == 0f) {
                val dy = event.y - touch.y
                touch.pull = LinePageGestures.pull((event.x - touch.x) / density, dy / density,
                    touch.top, touch.target.atTop())
                if (!touch.intercepted && dy > slop && touch.pull > 0f) intercept(touch, event)
                frame.invalidate()
            }
        }
        if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) {
            if (!touch.intercepted) {
                native()
                return send(event)
            }
            touch.finished = true
            if (action == MotionEvent.ACTION_UP) reset()
            if (touch.span == 0f && touch.pull == 1f && touch.target.atTop()) touch.target.reload()
            else if (touch.span > 0f && touch.size != touch.target.textSize) touch.target.resize(touch.size)
            return true
        }
        return touch.intercepted || send(event)
    }

    private fun intercept(touch: Touch, event: MotionEvent) {
        touch.intercepted = true
        val cancel = MotionEvent.obtain(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            send(cancel)
        } finally { cancel.recycle() }
    }

    fun draw(canvas: Canvas) {
        val current = active?.takeIf { !it.finished && it.intercepted && it.pull > 0f } ?: return
        val x = frame.width / 2f
        val y = density * (20f + 32f * current.pull)
        val radius = 12f * density
        ink.style = Paint.Style.FILL
        ink.color = LineFill.ground.of(frame.context)
        canvas.drawCircle(x, y, 20f * density, ink)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 3f * density
        ink.strokeCap = Paint.Cap.ROUND
        ink.color = LineWords.words.of(frame.context)
        canvas.drawArc(x - radius, y - radius, x + radius, y + radius, -90f, 360f * current.pull, false, ink)
    }
}
