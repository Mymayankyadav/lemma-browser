// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.approval.isB48Point
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.core.R
import kotlin.math.roundToInt

/** Seat-local reference only; discard it when its exact approval object retires. */
internal class B48ApprovalVisual(
    val owner: Any,
    val summary: B48StepSummary,
    val screenshot: DriveScreenshot?,
    val target: StepTarget?,
    private val bindingValid: Boolean = true,
) {
    val canPresent: Boolean get() = bindingValid &&
        (!summary.kind.isB48Point() || screenshot?.let(summary::matchesScreenshot) == true)

    fun invalidated() = B48ApprovalVisual(owner, summary, null, null, bindingValid = false)
}

/** Crop only the retained masked screenshot; never capture a new frame or read a page for this preview. */
internal class PointCrop private constructor(
    context: Context,
    private val crop: Bitmap,
    private val tone: B48SurfaceColors,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    init {
        contentDescription = context.getString(R.string.b48_point_preview)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onDraw(canvas: Canvas) {
        if (crop.isRecycled) return
        val edge = minOf(width, height).toFloat()
        if (edge <= 0) return
        val x = width / 2f
        val y = height / 2f
        canvas.drawBitmap(crop, null, RectF(x - edge / 2, y - edge / 2, x + edge / 2, y + edge / 2), paint)
        val density = resources.displayMetrics.density
        val arm = 12f * density
        paint.style = Paint.Style.STROKE
        fun crosshair(color: Long, widthDp: Float) {
            paint.color = color.toInt()
            paint.strokeWidth = widthDp * density
            canvas.drawLine(x - arm, y, x + arm, y, paint)
            canvas.drawLine(x, y - arm, x, y + arm, paint)
        }
        crosshair(tone.crosshairHalo.toLong() and 0xFFFFFFFFL, 5f)
        crosshair(tone.crosshair.toLong() and 0xFFFFFFFFL, 2f)
        paint.style = Paint.Style.FILL
    }

    override fun onDetachedFromWindow() {
        crop.recycle()
        super.onDetachedFromWindow()
    }

    companion object {
        const val SIZE_DP = 160

        /** A private crop copy survives screenshot eviction, but only for this sheet's lifetime. */
        fun create(context: Context, visual: B48ApprovalVisual, palette: LemmaColors, look: B48V12Look? = null): PointCrop? {
            val tone = B48SurfaceLook.resolve(palette, look)
            val shot = visual.screenshot ?: return null
            val point = visual.summary.point ?: return null
            if (!visual.canPresent || shot.pixels.isRecycled ||
                shot.pixels.width != shot.width || shot.pixels.height != shot.height
            ) return null
            val size = (SIZE_DP * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
            val crop = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            return try {
                Canvas(crop).apply {
                    drawColor(tone.cropGround)
                    // Keep the crosshair centered even near a screenshot edge; pad outside the image.
                    translate(size / 2f, size / 2f)
                    scale(1f / shot.scale, 1f / shot.scale)
                    translate(-point.x.toFloat(), -point.y.toFloat())
                    drawBitmap(shot.pixels, null, RectF(0f, 0f, shot.width.toFloat(), shot.height.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG))
                }
                PointCrop(context, crop, tone)
            } catch (_: RuntimeException) {
                crop.recycle()
                null
            }
        }
    }
}

internal fun DriveChrome.pointApprovalRow(visual: B48ApprovalVisual): View? {
    val crop = PointCrop.create(context, visual, palette, b48Look) ?: return null
    val tone = B48SurfaceLook.resolve(palette, b48Look)
    val name = visual.target?.takeUnless { it.sensitive }?.name?.takeIf(String::isNotBlank)
    return horizontal().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, dp(8))
        addView(crop, LinearLayout.LayoutParams(dp(PointCrop.SIZE_DP), dp(PointCrop.SIZE_DP)))
        if (name != null) {
            addView(label(name, LemmaTokens.Type.supporting, tone.text.toLong() and 0xFFFFFFFFL),
                LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f).apply { marginStart = dp(8) })
        }
    }
}
