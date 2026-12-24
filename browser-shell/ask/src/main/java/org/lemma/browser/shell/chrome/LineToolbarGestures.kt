// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import org.lemma.browser.approvals.look.LineMotion
import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.approvals.look.PullAside
import kotlin.math.abs

internal fun lineDirection(dx: Float, dy: Float, canPutAside: Boolean): String? = when {
    maxOf(abs(dx), abs(dy)) < LineMotion.number("distances.touchMoves.px") -> null
    abs(dx) > abs(dy) -> "barSideways"
    dy < 0 -> "barUp"
    canPutAside -> "pullBarDown"
    else -> null
}

internal fun lineGestureCompletes(key: String, distance: Float, elapsed: Long): Boolean {
    val speed = distance / elapsed.coerceAtLeast(1)
    return distance >= LineMotion.number("distances.$key.px") || speed > LineMotion.number("distances.$key.orSpeed")
}

/** Lock direction once. A cancelled pull never commits the fallback. */
internal class LineToolbarGestures(
    context: Context,
    private val sideways: (Int) -> Unit,
    private val upwards: () -> Unit,
    private val services: () -> LineServices?,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private var x = 0f
    private var y = 0f
    private var start = 0L
    private var direction: String? = null
    private var pull: PullAside? = null

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = event.rawX
                y = event.rawY
                start = event.eventTime
                direction = null
                pull = null
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - x) / density
                val dy = (event.rawY - y) / density
                direction = lineDirection(dx, dy, services()?.putAside != null)
                if (direction == "pullBarDown") {
                    pull = services()?.pullAside
                    pull?.follow(dy)
                }
                return direction != null
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val key = direction ?: return false
        val dx = (event.rawX - x) / density
        val dy = (event.rawY - y) / density
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pull?.follow(0f)
            pull?.release(0f)
            direction = null
            return true
        }
        pull?.follow(dy.coerceAtLeast(0f))
        if (event.actionMasked != MotionEvent.ACTION_UP) return true
        val distance = when (key) { "barSideways" -> abs(dx); "barUp" -> -dy; else -> dy }
        val speed = distance / (event.eventTime - start).coerceAtLeast(1)
        if (pull != null) pull?.release(speed)
        else if (lineGestureCompletes(key, distance, event.eventTime - start)) {
            when (key) {
                "barSideways" -> sideways(if (dx < 0) 1 else -1)
                "barUp" -> upwards()
                else -> services()?.putAside?.invoke()
            }
        }
        direction = null
        return true
    }
}
