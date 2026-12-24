// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Coordinates are CSS pixels until projected against the actual, proved compositor bitmap.
 * Join at the previous strip's exclusive document end, never at the requested scroll offset. */
internal class ShotPosition(
    val top: Double, val height: Double, val full: Double, val header: Double, val footer: Double,
    val maximum: Double? = null,
) {
    fun valid() = listOf(top, height, full, header, footer).all { it.isFinite() && it >= 0 } &&
        height >= 24 && full > 0 && top + height <= maxOf(full, height) + 1 &&
        (maximum == null || maximum.isFinite() && maximum >= 0 && top <= maximum + .001 &&
            abs(maximum + height - full) <= 1) &&
        header + footer < height - 8
}

internal class ShotPlan(first: ShotPosition, val width: Int, val rows: Int) {
    private val viewport = first.height
    private val length = first.full
    private val maximum = first.maximum
    private val scale = rows / viewport
    val total: Int
    private var cursor = 0
    private var last = -1.0
    private var pieces = 0

    init {
        require(width > 0 && rows > 0 && first.valid() && first.top == 0.0 && scale >= 1.0)
        // The last reachable top and the measured viewport share the same CSS
        // coordinates. Keep the original projection when the peer lacks that range.
        val extent = maximum?.let { it + viewport } ?: maxOf(viewport, length)
        total = (extent * scale).roundToInt().coerceAtMost(20_000)
        require(width.toLong() * total <= 32_000_000)
    }

    class Join(val begin: Int, val end: Int, val destination: Int, val next: Double?) {
        fun count(places: List<Double>, scale: Double): Int =
            places.count { it * scale >= begin && it * scale < end }
    }

    fun join(position: ShotPosition, width: Int, height: Int): Join? {
        if (this.width != width || rows != height || !position.valid() || position.height != viewport ||
            position.full != length || position.maximum != maximum || position.top <= last ||
            pieces >= 256 || cursor == total) return null
        val top = (position.top * scale).roundToInt()
        val start = cursor - top
        val header = if (last < 0) 0 else ceil(position.header * scale).toInt()
        if (start !in header until rows) return null
        val bottom = if (top + rows >= total) total - top else floor((viewport - position.footer) * scale).toInt()
        if (bottom <= start) return null
        val previous = cursor
        cursor = top + bottom
        last = position.top
        pieces++
        // Small overlap absorbs the browser's fractional scroll rounding. A snap or a
        // changing page that leaves any gap is refused rather than saving a broken file.
        val next = if (cursor == total) null else cursor / scale - position.header - 2
        if (next != null && next <= position.top) return null
        return Join(start, bottom, previous, next)
    }
}
