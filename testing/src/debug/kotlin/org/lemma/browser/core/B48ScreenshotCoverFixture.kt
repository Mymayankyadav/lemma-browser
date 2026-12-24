// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import org.lemma.browser.agent.ScreenshotMask
import kotlin.math.ceil
import kotlin.math.floor

/**
 * B48 Part A · [ScreenshotMask.cover] is the Drive screenshot's mask: full resolution, every mask rectangle solid.
 * Debug-only synthetic check; it uses no page and no device state.
 */
object B48ScreenshotCoverFixture {
    fun verify() {
        // A checkerboard, so any resampling or blur of the unmasked area would show.
        val width = 360
        val height = 600
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) for (x in 0 until width) {
            source.setPixel(x, y, if ((x / 3 + y / 3) % 2 == 0) Color.rgb(250, 250, 250) else Color.rgb(10, 20, 30))
        }
        // The view is 180 x 300 CSS pixels at two device pixels each.
        val rectangles = listOf(RectF(20f, 30f, 120f, 70f), RectF(0f, 200f, 180f, 240f), RectF(150.5f, 280.25f, 180f, 300f))
        val mask = ScreenshotMask(180f, 300f, rectangles, Color.rgb(77, 88, 99))
        val covered = checkNotNull(mask.cover(source)) { "cover returned nothing" }
        try {
            check(covered.width == width && covered.height == height) { "cover must not resample: ${covered.width}x${covered.height}" }
            check(covered !== source && !source.isRecycled) { "cover returns a copy and leaves the source alone" }
            val cover = ScreenshotMask.COVER
            val inside = BooleanArray(width * height)
            for (rect in rectangles) {
                // The same rounding as the painter, with its one pixel of margin.
                val left = (floor(rect.left * 2) - 1).toInt().coerceIn(0, width)
                val top = (floor(rect.top * 2) - 1).toInt().coerceIn(0, height)
                val right = (ceil(rect.right * 2) + 1).toInt().coerceIn(0, width)
                val bottom = (ceil(rect.bottom * 2) + 1).toInt().coerceIn(0, height)
                for (y in top until bottom) for (x in left until right) {
                    inside[y * width + x] = true
                    check(covered.getPixel(x, y) == cover) {
                        "pixel $x,$y of a mask rectangle is #${Integer.toHexString(covered.getPixel(x, y))}, not the cover colour"
                    }
                }
            }
            // Everything else is the source, bit for bit.
            for (y in 0 until height) for (x in 0 until width) {
                if (!inside[y * width + x]) check(covered.getPixel(x, y) == source.getPixel(x, y)) { "pixel $x,$y changed outside every mask" }
            }
            // The blur the older callers keep is a different image altogether.
            val blurred = checkNotNull(mask.blur(source))
            try {
                check(blurred.width != width) { "blur keeps its own coarse grid for its own callers" }
            } finally {
                blurred.recycle()
            }
        } finally {
            covered.recycle()
            source.recycle()
        }
    }
}
