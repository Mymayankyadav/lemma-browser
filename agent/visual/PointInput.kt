// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** Geometry only. Native delivery must use the existing guarded input fence. */
internal object PointInput {
    data class ViewPoint(val x: Float, val y: Float)

    /** Gecko's Android HandleMotionEvent floors each surface coordinate to a
     * ScreenIntPoint. Resolve and classify that same pixel before arming input.
     * A fractional coordinate can select a different row across a nested list seam.
     */
    fun map(point: ScreenPoint, scale: Float): ViewPoint {
        require(scale.isFinite() && scale > 0f && scale <= 1f)
        return ViewPoint(floor(point.x / scale), floor(point.y / scale))
    }

    /** Only DOWN has to be inside the image. A captured scroll can continue past
     * the view edge without a second DOWN on a different control or scroller.
     */
    fun scrollEnd(from: ViewPoint, dx: Int, dy: Int, scale: Float): ViewPoint {
        require(scale.isFinite() && scale > 0f && scale <= 1f)
        require(dx in -ScreenPoint.MAX..ScreenPoint.MAX && dy in -ScreenPoint.MAX..ScreenPoint.MAX)
        return ViewPoint(from.x - dx / scale, from.y - dy / scale)
    }

    /** Keep the full displacement. For a swipe longer than the viewport, build
     * speed along the same line so native scrolling carries through release.
     */
    fun scrollPath(
        from: ViewPoint, to: ViewPoint, dx: Float, dy: Float,
        viewWidth: Int = Int.MAX_VALUE, viewHeight: Int = Int.MAX_VALUE,
    ): List<ViewPoint> {
        val distance = maxOf(abs(to.x - from.x), abs(to.y - from.y))
        val requested = maxOf(abs(dx), abs(dy))
        require(viewWidth > 0 && viewHeight > 0)
        val acceleration = maxOf(requested / distance.coerceAtLeast(1f),
            abs(dx) / viewWidth, abs(dy) / viewHeight).coerceIn(1f, 3f)
        return (1..12).map { step ->
            val fraction = (step / 12f).pow(acceleration)
            ViewPoint(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
        }
    }

    private fun scrollOffset(durationMs: Long, moves: Int, sample: Int): Long =
        durationMs * sample / moves

    /** Stamp the planned path in Android uptime. A delayed UI turn must not
     * turn the end of a swipe into a pause or compress the remaining samples.
     * DOWN is sample zero. UP releases the last MOVE at its own position.
     */
    fun scrollEventTime(downAt: Long, durationMs: Long, moves: Int, sample: Int, now: Long): Long =
        minOf(now, downAt + scrollOffset(durationMs, moves, sample))

    /** Each deadline is relative to DOWN. A slow callback cannot shift the
     * remaining deadlines, and overdue moves still use separate UI turns.
     */
    fun moveDelay(durationMs: Long, moves: Int, delivered: Int, elapsedMs: Long): Long =
        (scrollOffset(durationMs, moves, delivered + 1) - elapsedMs).coerceAtLeast(1L)

    /** Twelve equally spaced move positions, including the release position. */
    fun dragPath(from: ViewPoint, to: ViewPoint): List<ViewPoint> = (1..12).map { step ->
        val fraction = step / 12f
        ViewPoint(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
    }
}
