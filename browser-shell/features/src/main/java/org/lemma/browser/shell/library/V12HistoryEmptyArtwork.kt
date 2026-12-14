// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** A decorative open scrapbook, based on the empty History frame. */
internal class V12HistoryEmptyArtwork(context: Context) : Drawable() {
    private val w = context.dp(144)
    private val h = context.dp(112)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 144f, bounds.height() / 112f)
        canvas.rotate(-11f, 72f, 56f)
        fun box(left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Long) {
            paint.color = color.toInt()
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        }
        box(7f, 21f, 137f, 94f, 5f, 0xFF385C8B)
        box(11f, 25f, 133f, 90f, 3f, 0xFF9CAEB5)
        box(15f, 29f, 88f, 86f, 2f, 0xFFF0CE95)
        box(91f, 29f, 129f, 86f, 2f, 0xFFE3C69D)
        box(21f, 34f, 74f, 64f, 3f, 0xFF41638E)
        box(25f, 36f, 70f, 50f, 1f, 0xFFA9BAC0)
        box(40f, 60f, 53f, 63f, 1f, 0xFFD77E6B)
        box(96f, 33f, 122f, 53f, 2f, 0xFFB1C6C0)
        box(97f, 57f, 108f, 77f, 1f, 0xFFD98175)
        box(110f, 56f, 123f, 79f, 1f, 0xFF42638C)
        box(112f, 58f, 121f, 66f, 1f, 0xFFF7E7BC)
        paint.color = 0xFF537B6F.toInt()
        paint.strokeWidth = 1.5f
        canvas.drawLine(108f, 48f, 109f, 36f, paint)
        canvas.drawLine(109f, 42f, 115f, 38f, paint)
        canvas.drawLine(109f, 43f, 103f, 39f, paint)
        canvas.restore()
    }

    override fun getIntrinsicWidth() = w
    override fun getIntrinsicHeight() = h
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
