// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Neutral placeholder for an unavailable Personal page thumbnail, never a fabricated document. */
internal class B47TabPreviewDrawable(private val surface: Int, private val line: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 100f, bounds.height() / 100f)
        paint.color = surface
        canvas.drawRect(0f, 0f, 100f, 100f, paint)
        paint.color = line
        canvas.drawRoundRect(6f, 12f, 43f, 18f, 3f, 3f, paint)
        canvas.drawRoundRect(6f, 25f, 94f, 64f, 3f, 3f, paint)
        canvas.drawRoundRect(6f, 70f, 94f, 76f, 3f, 3f, paint)
        canvas.drawRoundRect(6f, 82f, 75f, 88f, 3f, 3f, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
