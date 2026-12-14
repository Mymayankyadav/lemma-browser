// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint
import kotlin.math.abs

/** Pure comparison of two equally scaled, masked ARGB images; unknown data is never considered fresh. */
internal object RegionCheck {
    const val LIMIT = 0.06
    private const val HALF = 32

    private fun grey(pixel: Int): Double =
        (0.299 * (pixel ushr 16 and 255) + 0.587 * (pixel ushr 8 and 255) +
            0.114 * (pixel and 255)) / 255.0

    fun difference(
        old: IntArray, fresh: IntArray, width: Int, height: Int, point: ScreenPoint,
    ): Double? {
        if (width <= 0 || height <= 0 || width.toLong() * height != old.size.toLong() ||
            old.size != fresh.size || point.x >= width || point.y >= height) return null
        val left = maxOf(0, point.x - HALF)
        val top = maxOf(0, point.y - HALF)
        val right = minOf(width, point.x + HALF)
        val bottom = minOf(height, point.y + HALF)
        var sum = 0.0
        for (y in top until bottom) for (x in left until right) {
            val index = y * width + x
            sum += abs(grey(old[index]) - grey(fresh[index]))
        }
        return sum / ((right - left) * (bottom - top))
    }

    fun fresh(old: IntArray, current: IntArray, width: Int, height: Int, point: ScreenPoint): Boolean =
        difference(old, current, width, height, point)?.let { it <= LIMIT } == true
}
