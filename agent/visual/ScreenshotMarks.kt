// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import kotlin.math.ceil

/** Pure, image-pixel layout: Android painting happens only after layout succeeds. */
object ScreenshotMarks {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun overlaps(other: Box) =
            left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }

    data class Target(val ref: String, val rect: Box)
    data class Label(val number: Int, val ref: String, val rect: Box)

    fun layout(
        rects: List<Target>, width: Int, height: Int, masked: List<Box>, textPixels: Float = 11f, externallyPlaced: Set<String> = emptySet(),
    ): List<Label> {
        require(width > 0 && height > 0 && textPixels.isFinite() && textPixels > 0f)
        val marks = mutableListOf<Label>()
        val refs = mutableSetOf<String>()
        val labelHeight = ceil(textPixels * 1.6f).toInt().coerceAtLeast(1)
        for ((ref, rect) in rects) {
            val number = ref.takeIf { it.matches(Regex("e[1-9][0-9]*")) }
                ?.drop(1)?.toIntOrNull() ?: continue
            if (!refs.add(ref) || rect.left >= rect.right || rect.top >= rect.bottom ||
                rect.right <= 0 || rect.bottom <= 0 || rect.left >= width || rect.top >= height) continue
            val labelWidth = ceil(textPixels * (number.toString().length + 1)).toInt().coerceAtLeast(1)
            if (labelWidth > width || labelHeight > height) continue
            if (masked.any(rect::overlaps)) {
                // A non-sensitive range control stays completely masked. Its small badge can
                // occupy a safe margin above the control and never paints onto the mask.
                if (ref in externallyPlaced) {
                    val smallHeight = minOf(labelHeight, 20)
                    val left = rect.left.coerceIn(0, width - labelWidth)
                    // Projected masks include the native cover and resampling margins.
                    // Start above their actual footprint, not above the unpadded control.
                    val bottom = masked.filter(rect::overlaps).minOf { it.top }
                    val top = bottom - smallHeight
                    val badge = Box(left, top, left + labelWidth, top + smallHeight)
                    if (top >= 0 && badge.bottom <= height && masked.none(badge::overlaps) &&
                        marks.none { it.rect.overlaps(badge) }) marks.add(Label(number, ref, badge))
                }
                continue
            }
            var x = rect.left.coerceIn(0, width - labelWidth)
            var y = rect.top.coerceIn(0, height - labelHeight)
            val startX = x
            // Search to the right, then down. Jump beyond each obstacle rather
            // than testing every pixel. No label may enter a masked region.
            while (y <= height - labelHeight) {
                val box = Box(x, y, x + labelWidth, y + labelHeight)
                val obstacles = masked.filter(box::overlaps) +
                    marks.map { it.rect }.filter(box::overlaps)
                if (obstacles.isEmpty()) {
                    marks.add(Label(number, ref, box))
                    break
                }
                val next = obstacles.maxOf { it.right }
                if (next <= width - labelWidth) x = next
                else {
                    x = startX
                    y += labelHeight
                }
            }
        }
        return marks
    }
}
