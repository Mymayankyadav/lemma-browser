// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint
import kotlin.math.abs
import kotlin.math.pow

/** Geometry only. Native delivery must use the existing guarded input fence. */
internal object PointInput {
    data class ViewPoint(val x: Float, val y: Float)

    fun map(point: ScreenPoint, scale: Float): ViewPoint {
        require(scale.isFinite() && scale > 0f && scale <= 1f)
        return ViewPoint(point.x / scale, point.y / scale)
    }

    /** Only DOWN has to be inside the image. A captured scroll can continue past
     * the view edge without a second DOWN on a different control or scroller.
     */
    fun scrollEnd(from: ViewPoint, dx: Int, dy: Int, scale: Float): ViewPoint {
        require(scale.isFinite() && scale > 0f && scale <= 1f)
        require(dx in -ScreenPoint.MAX..ScreenPoint.MAX && dy in -ScreenPoint.MAX..ScreenPoint.MAX)
        return ViewPoint(from.x - dx / scale, from.y - dy / scale)
    }

    /** Retain the requested release speed when the viewport clips a long swipe. */
    fun scrollPath(from: ViewPoint, to: ViewPoint, dx: Float, dy: Float): List<ViewPoint> {
        val distance = maxOf(abs(to.x - from.x), abs(to.y - from.y))
        val requested = maxOf(abs(dx), abs(dy))
        val acceleration = (requested / distance.coerceAtLeast(1f)).coerceIn(1f, 3f)
        return (1..12).map { step ->
            val fraction = (step / 12f).pow(acceleration)
            ViewPoint(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
        }
    }

    /** Twelve equally spaced move positions, including the release position. */
    fun dragPath(from: ViewPoint, to: ViewPoint): List<ViewPoint> = (1..12).map { step ->
        val fraction = step / 12f
        ViewPoint(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
    }
}
