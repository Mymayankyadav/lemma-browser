// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

data class CompanionRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun valid() = listOf(left, top, right, bottom).all(Float::isFinite) && right > left && bottom > top
}

enum class CompanionMaskReason(val wire: String) {
    PASSWORD("password"), OTP("otp"), PIN("pin"), CARD("card"), PAYMENT("payment"),
}

data class CompanionMask(val rect: CompanionRect, val reason: CompanionMaskReason? = null)
data class CompanionJpeg(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val redactions: List<CompanionMask>,
)

/** The only encoder for Companion images. Web pixels are painted on a private copy before scaling. */
object CompanionPixels {
    const val MAX_EDGE = 1600
    const val MAX_BYTES = 1_048_576
    private const val MAX_PIXELS = 16_000_000L
    private const val MASK_PADDING = 4
    const val COVER = Color.BLACK

    fun page(
        source: Bitmap,
        viewportWidth: Float,
        viewportHeight: Float,
        crop: CompanionRect?,
        masks: List<CompanionMask>,
    ): CompanionJpeg? {
        if (source.width.toLong() * source.height > MAX_PIXELS ||
            !viewportWidth.isFinite() || !viewportHeight.isFinite() ||
            viewportWidth <= 0 || viewportHeight <= 0 || masks.any { !it.rect.valid() }
        ) return null
        val full = Rect(0, 0, source.width, source.height)
        val scaleX = source.width / viewportWidth
        val scaleY = source.height / viewportHeight
        fun bounds(rect: CompanionRect, padding: Int) = Rect(
            (floor(rect.left * scaleX).toInt() - padding).coerceIn(0, source.width),
            (floor(rect.top * scaleY).toInt() - padding).coerceIn(0, source.height),
            (ceil(rect.right * scaleX).toInt() + padding).coerceIn(0, source.width),
            (ceil(rect.bottom * scaleY).toInt() + padding).coerceIn(0, source.height),
        )
        val region = if (crop == null) full else {
            if (!crop.valid()) return null
            bounds(crop, 0).takeUnless(Rect::isEmpty) ?: return null
        }
        val protected = source.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        try {
            val canvas = Canvas(protected)
            val paint = Paint().apply { color = COVER }
            val redactions = mutableListOf<Pair<Rect, CompanionMaskReason>>()
            for (mask in masks) {
                val box = bounds(mask.rect, MASK_PADDING)
                if (box.isEmpty) continue
                canvas.drawRect(box, paint)
                val reason = mask.reason
                if (reason != null && box.intersect(region)) redactions.add(box to reason)
            }
            // A fragmented form can exceed the wire metadata budget. Coalesce by category.
            val report = if (redactions.size <= 48) redactions else redactions.groupBy({ it.second }, { it.first })
                .map { (reason, boxes) -> Rect(boxes.first()).apply { boxes.drop(1).forEach(::union) } to reason }
            return encode(protected, region, report)
        } finally {
            protected.recycle()
        }
    }

    /** A local file selected by the owner is decoded to pixels. JPEG contains no source metadata. */
    fun file(source: Bitmap): CompanionJpeg? = if (source.width.toLong() * source.height > MAX_PIXELS) null
        else encode(source, Rect(0, 0, source.width, source.height), emptyList())

    private fun encode(
        bitmap: Bitmap,
        crop: Rect,
        redactions: List<Pair<Rect, CompanionMaskReason>>,
    ): CompanionJpeg? {
        var edge = MAX_EDGE
        while (edge >= 400) {
            val scale = minOf(1f, edge.toFloat() / maxOf(crop.width(), crop.height()))
            val width = (crop.width() * scale).roundToInt().coerceAtLeast(1)
            val height = (crop.height() * scale).roundToInt().coerceAtLeast(1)
            val raster = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(raster)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(bitmap, crop, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                for (quality in listOf(88, 76, 64, 50)) {
                    val output = ByteArrayOutputStream()
                    if (!raster.compress(Bitmap.CompressFormat.JPEG, quality, output)) return null
                    if (output.size() > MAX_BYTES) continue
                    val dx = width.toFloat() / crop.width()
                    val dy = height.toFloat() / crop.height()
                    val scaled = redactions.map { (box, reason) ->
                        CompanionMask(
                            CompanionRect(
                                floor((box.left - crop.left) * dx),
                                floor((box.top - crop.top) * dy),
                                ceil((box.right - crop.left) * dx).coerceAtMost(width.toFloat()),
                                ceil((box.bottom - crop.top) * dy).coerceAtMost(height.toFloat()),
                            ),
                            reason,
                        )
                    }
                    return CompanionJpeg(output.toByteArray(), width, height, scaled)
                }
            } finally {
                raster.recycle()
            }
            edge = (edge * 0.75f).toInt()
        }
        return null
    }
}
