// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint

/** Geometry only. Native delivery must use the existing guarded input fence. */
internal object PointInput {
    data class ViewPoint(val x: Float, val y: Float)

    fun map(point: ScreenPoint, scale: Float): ViewPoint {
        require(scale.isFinite() && scale > 0f && scale <= 1f)
        return ViewPoint(point.x / scale, point.y / scale)
    }

    /** Twelve equally spaced move positions, including the release position. */
    fun dragPath(from: ViewPoint, to: ViewPoint): List<ViewPoint> = (1..12).map { step ->
        val fraction = step / 12f
        ViewPoint(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
    }
}
