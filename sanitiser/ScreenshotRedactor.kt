// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** A screenshot leaves the browser only after pixel detail and private regions have been removed. */
internal data class ScreenshotMask(
    val viewportWidth: Float,
    val viewportHeight: Float,
    val rectangles: List<RectF>,
    private val paint: Int,
) {
    companion object {
        /** The solid grey every private region is painted in (the same grey [crop] and [blur] use). */
        val COVER: Int = Color.rgb(108, 108, 108)

        fun parse(plan: JSONObject): ScreenshotMask? {
            val viewport = plan.optJSONObject("view") ?: return null
            val width = viewport.optDouble("width").toFloat()
            val height = viewport.optDouble("height").toFloat()
            if (!width.isFinite() || !height.isFinite() || width <= 0 || height <= 0) return null
            val rgb = plan.optJSONArray("color") ?: return null
            if (rgb.length() != 3 || (0..2).any { rgb.optInt(it, -1) !in 32..223 }) return null
            val raw = plan.optJSONArray("rectangles") ?: return null
            if (raw.length() !in 1..1024) return null
            val rectangles = ArrayList<RectF>(raw.length())
            for (index in 0 until raw.length()) {
                val box = raw.optJSONArray(index) ?: return null
                if (box.length() != 4) return null
                val points = FloatArray(4) { box.optDouble(it).toFloat() }
                if (points.any { !it.isFinite() }) return null
                val rect = RectF(points[0], points[1], points[2], points[3])
                if (rect.isEmpty || rect.left < 0 || rect.top < 0 ||
                    rect.right > width + 0.01f || rect.bottom > height + 0.01f
                ) return null
                rectangles.add(rect)
            }
            return ScreenshotMask(width, height, rectangles, Color.rgb(rgb.getInt(0), rgb.getInt(1), rgb.getInt(2)))
        }
    }

    /** Match the opaque paint in the captured frame, including the unpredictable witness patch. */
    fun isPaintedIn(source: Bitmap): Boolean {
        if (source.width.toLong() * source.height > 16_000_000L) return false
        val scaleX = source.width / viewportWidth
        val scaleY = source.height / viewportHeight
        val row = IntArray(source.width)
        var remaining = 16_000_000L
        for (rect in rectangles) {
            val left = floor(rect.left * scaleX).toInt().coerceIn(0, source.width)
            val right = ceil(rect.right * scaleX).toInt().coerceIn(0, source.width)
            val top = floor(rect.top * scaleY).toInt().coerceIn(0, source.height)
            val bottom = ceil(rect.bottom * scaleY).toInt().coerceIn(0, source.height)
            val width = right - left
            if (width <= 0 || bottom <= top) return false
            remaining -= width.toLong() * (bottom - top)
            if (remaining < 0) return false
            for (y in top until bottom) {
                source.getPixels(row, 0, width, left, y, width, 1)
                for (x in 0 until width) {
                    val pixel = row[x]
                    if (Color.alpha(pixel) != 255 || abs(Color.red(pixel) - Color.red(paint)) > 2 ||
                        abs(Color.green(pixel) - Color.green(paint)) > 2 ||
                        abs(Color.blue(pixel) - Color.blue(paint)) > 2
                    ) return false
                }
            }
        }
        return true
    }

    /** Local approval UI receives a crop with the same sensitive-region masks. */
    fun crop(source: Bitmap, target: TargetRect): Bitmap? {
        val scaleX = source.width / viewportWidth
        val scaleY = source.height / viewportHeight
        val left = floor(target.left * scaleX).toInt().coerceIn(0, source.width)
        val top = floor(target.top * scaleY).toInt().coerceIn(0, source.height)
        val right = ceil(target.right * scaleX).toInt().coerceIn(0, source.width)
        val bottom = ceil(target.bottom * scaleY).toInt().coerceIn(0, source.height)
        val region = Rect(left, top, right, bottom)
        if (region.isEmpty) return null
        val scale = minOf(1f, 420f / max(region.width(), region.height()))
        val width = (region.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (region.height() * scale).roundToInt().coerceAtLeast(1)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawBitmap(source, region, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        val cover = Paint().apply { color = Color.rgb(108, 108, 108) }
        for (rect in rectangles) canvas.drawRect(
            floor((rect.left * scaleX - left) * scale) - 1f,
            floor((rect.top * scaleY - top) * scale) - 1f,
            ceil((rect.right * scaleX - left) * scale) + 1f,
            ceil((rect.bottom * scaleY - top) * scale) + 1f,
            cover,
        )
        return result
    }

    /**
     * B48 · the Drive screenshot Claude can point at. A full-resolution copy of [source] with every mask
     * rectangle painted solid in [COVER] (one pixel of margin, as [crop] does). It is never downsampled, so
     * the rest of the view stays legible. Only the Drive screenshot path calls it; [blur] keeps serving the
     * existing callers. A frame that [isPaintedIn] has not proved is never passed here.
     */
    fun cover(source: Bitmap): Bitmap? {
        if (source.isRecycled || source.width.toLong() * source.height > 16_000_000L) return null
        val result = source.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val canvas = Canvas(result)
        val scaleX = source.width / viewportWidth
        val scaleY = source.height / viewportHeight
        val solid = Paint().apply { color = COVER; style = Paint.Style.FILL; isAntiAlias = false }
        for (rect in rectangles) canvas.drawRect(
            floor(rect.left * scaleX) - 1f, floor(rect.top * scaleY) - 1f,
            ceil(rect.right * scaleX) + 1f, ceil(rect.bottom * scaleY) + 1f, solid,
        )
        return result
    }

    fun blur(source: Bitmap): Bitmap? {
        if (source.width.toLong() * source.height > 16_000_000L) return null
        // Downsampling to a fixed grid removes the fine detail even in page-drawn controls
        // that the DOM cannot inspect, such as a closed shadow tree.
        val scale = 32f / max(source.width, source.height)
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        val thumbnail = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(thumbnail)
            canvas.drawBitmap(source, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
            val cover = Paint().apply { color = Color.rgb(108, 108, 108) }
            for (rect in rectangles) {
                val x = width / viewportWidth
                val y = height / viewportHeight
                canvas.drawRect(
                    floor(rect.left * x) - 1f, floor(rect.top * y) - 1f,
                    ceil(rect.right * x) + 1f, ceil(rect.bottom * y) + 1f, cover,
                )
            }
            return Bitmap.createScaledBitmap(thumbnail, width * 8, height * 8, true)
        } finally {
            thumbnail.recycle()
        }
    }
}
