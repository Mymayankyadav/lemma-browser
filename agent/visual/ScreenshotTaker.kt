// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.classify.ProviderOrigins
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.floor

/** Consumes only a verified, already-masked bitmap. Never captures a raw view. */
object ScreenshotTaker {
    data class Binding(
        val tabId: String,
        val navigation: Long,
        val documentEpoch: Long,
        val scrollX: Int,
        val scrollY: Int,
        val viewWidth: Int,
        val viewHeight: Int,
    )

    /**
     * [rects], [masked] and [frames] are in view pixels, not CSS pixels.
     * [masked] must include the full painted redaction footprint including
     * its sampling margin. Unknown frame origins are treated as private.
     */
    data class Frame(val origin: String?, val rect: ScreenshotMarks.Box)

    /** Payment, sign-in and human-check frames are black. A frame with no authenticated origin is black too. */
    private fun isProvider(origin: String): Boolean = ProviderOrigins.isProvider(origin)

    fun take(
        ref: ScreenshotRef,
        bitmap: Bitmap,
        binding: Binding,
        density: Float,
        rects: List<ScreenshotMarks.Target>,
        masked: List<ScreenshotMarks.Box>,
        frames: List<Frame>,
        current: () -> Boolean,
        externalRefs: Set<String> = emptySet(),
    ): DriveScreenshot? {
        val (tabId, navigation, documentEpoch, scrollX, scrollY, viewWidth, viewHeight) = binding
        if (bitmap.isRecycled || viewWidth <= 0 || viewHeight <= 0 ||
            !density.isFinite() || density <= 0f || !current()) {
            Log.w("B48", "Screenshot taker refused: bitmap, viewport, density or capture binding invalid")
            return null
        }
        val initialScale = minOf(
            ScreenshotScaling.scaleFor(viewWidth, viewHeight),
            bitmap.width.toFloat() / viewWidth, bitmap.height.toFloat() / viewHeight,
        )
        var pixels: Bitmap? = null
        var coveredSource: Bitmap? = null
        val privateFrames = frames.filter { it.origin == null || isProvider(it.origin) || !providerInventoryReady }
            .map { it.rect }
        var marks = emptyList<ScreenshotMark>()
        try {
            // Black out frame footprints on a copy before any further scaling.
            // Expand a source pixel on each edge for the resampling footprint.
            val safeSource = if (privateFrames.isEmpty()) bitmap else {
                val covered = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: run {
                    Log.w("B48", "Screenshot provider cover bitmap copy failed")
                    return null
                }
                coveredSource = covered
                val canvas = Canvas(covered)
                val cover = Paint().apply { color = Color.BLACK }
                val sx = bitmap.width.toDouble() / viewWidth
                val sy = bitmap.height.toDouble() / viewHeight
                for (box in privateFrames) canvas.drawRect(
                    (floor(box.left * sx) - 1).toFloat(), (floor(box.top * sy) - 1).toFloat(),
                    (ceil(box.right * sx) + 1).toFloat(), (ceil(box.bottom * sy) + 1).toFloat(), cover,
                )
                covered
            }
            val encoded = ScreenshotScaling.encode(initialScale) { scale, quality ->
                if (!current()) {
                    Log.w("B48", "Screenshot capture binding changed before encoding")
                    return@encode null
                }
                val width = ScreenshotScaling.dimension(viewWidth, scale)
                val height = ScreenshotScaling.dimension(viewHeight, scale)
                fun project(rect: ScreenshotMarks.Box) = ScreenshotMarks.Box(
                    floor(rect.left.toDouble() * scale).toInt().coerceIn(0, width),
                    floor(rect.top.toDouble() * scale).toInt().coerceIn(0, height),
                    ceil(rect.right.toDouble() * scale).toInt().coerceIn(0, width),
                    ceil(rect.bottom.toDouble() * scale).toInt().coerceIn(0, height),
                )
                pixels?.recycle()
                pixels = null
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                pixels = image
                val canvas = Canvas(image)
                canvas.drawBitmap(safeSource, null, RectF(0f, 0f, width.toFloat(), height.toFloat()),
                    Paint(Paint.FILTER_BITMAP_FLAG))
                val textPixels = 11f * density * scale
                marks = ScreenshotMarks.layout(
                    rects.map { ScreenshotMarks.Target(it.ref, project(it.rect)) },
                    width, height, masked.map(::project) + privateFrames.map(::project), textPixels, externalRefs,
                ).map { mark ->
                    val box = mark.rect
                    ScreenshotMark(mark.number, mark.ref, box.left, box.top, box.right, box.bottom)
                }
                val marked = if (marks.isEmpty()) image else image.copy(Bitmap.Config.ARGB_8888, true)
                    ?: return@encode null
                try {
                    if (marked !== image) draw(Canvas(marked), marks, textPixels)
                    ByteArrayOutputStream().use { output ->
                        if (marked.compress(Bitmap.CompressFormat.JPEG, quality, output)) output.toByteArray() else null
                    }
                } finally {
                    if (marked !== image) marked.recycle()
                }
            } ?: run {
                Log.w("B48", "Screenshot encoding failed")
                return null
            }
            val image = pixels ?: return null
            if (!current()) {
                Log.w("B48", "Screenshot capture binding changed before publication")
                return null
            }
            if (marks.size < rects.size) Log.w("B48", "Screenshot marks omitted: mask overlap, bounds, duplicate or no safe placement")
            val screenshot = DriveScreenshot(ref, tabId, encoded.jpeg, image.width, image.height,
                encoded.scale, navigation, documentEpoch, scrollX, scrollY, viewWidth, viewHeight, marks, image)
            pixels = null // ownership passes to the seat
            return screenshot
        } catch (_: RuntimeException) {
            Log.w("B48", "Screenshot bitmap transform or encode failed")
            return null
        } finally {
            pixels?.recycle()
            coveredSource?.recycle()
        }
    }

    // The page map reports each frame's origin from the browser's own frame identity (B48 Part E),
    // never from iframe.src. Frames without one arrive with a null origin and are black.
    private const val providerInventoryReady = true

    private fun draw(canvas: Canvas, marks: List<ScreenshotMark>, textPixels: Float) {
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(168, 71, 109) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = textPixels
            textAlign = Paint.Align.CENTER
        }
        val metrics = text.fontMetrics
        for (mark in marks) {
            val rect = RectF(mark.left.toFloat(), mark.top.toFloat(), mark.right.toFloat(), mark.bottom.toFloat())
            val radius = minOf(rect.width(), rect.height()) / 4f
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawRoundRect(rect, radius, radius, background)
            canvas.drawText(mark.number.toString(), rect.centerX(),
                rect.centerY() - (metrics.ascent + metrics.descent) / 2f, text)
            canvas.restore()
        }
    }
}
