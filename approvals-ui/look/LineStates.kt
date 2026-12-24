// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.core.R

object LineStates {
    fun state(
        context: Context, title: CharSequence, message: CharSequence, action: View? = null,
        drawing: Int = R.drawable.line_sign_empty, failed: Boolean = false,
    ) = context.column().apply {
        gravity = if (failed) Gravity.START else Gravity.CENTER
        inset(if (failed) 24 else 20, 20)
        addView(context.lineIcon(drawing, 54, null),
            LinearLayout.LayoutParams(context.lineDp(if (failed) 225 else 150), context.lineDp(if (failed) 81 else 54)))
        val type = if (failed) LineType(30f, 34f, 640) else LineType(23f, 28f, 640)
        addView(context.lineWords(title, type, balanced = true).apply {
            gravity = if (failed) Gravity.START else Gravity.CENTER
            inset(0, 12)
        })
        addView(context.lineWords(message, LineType(18f, 24f, 460), LineWords.quiet, true).apply {
            maxWidth = context.lineDp(290)
            gravity = if (failed) Gravity.START else Gravity.CENTER
        })
        if (action != null) addView(action, full().apply { topMargin = context.lineDp(20) })
    }

    /** A finite loading mark. No repeating spinner or shimmer. */
    fun waiting(context: Context, label: CharSequence, private: Boolean = false): View = object : View(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (if (private) LineFill.privateLight else LineWords.words).of(context)
            strokeWidth = 2.6f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (if (private) LineFill.privateLight else LineWords.loopDot).of(context)
        }
        init {
            contentDescription = label
            minimumWidth = context.lineDp(28)
            minimumHeight = context.lineDp(28)
        }
        override fun onDraw(canvas: Canvas) {
            val density = resources.displayMetrics.density
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(density, density)
            canvas.drawArc(-10f, -10f, 10f, 10f, -90f, 270f, false, ink)
            canvas.drawCircle(0f, -10f, 4f, dot)
        }
    }

    fun waitingRows(context: Context, count: Int): View = object : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.6f }
        init {
            require(count > 0)
            minimumHeight = context.lineDp(66 * count)
            minimumWidth = context.lineDp(28)
        }
        override fun onDraw(canvas: Canvas) {
            val density = resources.displayMetrics.density
            canvas.scale(density, density)
            pen.color = LineWords.dotQuiet.of(context)
            canvas.drawLine(14f, 33f, 14f, 66f * count - 33f, pen)
            repeat(count) { row ->
                pen.color = (if (row == 0) LineWords.loopDot else LineWords.dotQuiet).of(context)
                canvas.drawCircle(14f, row * 66f + 33f, if (row == 0) 5f else 4f, pen)
            }
        }
    }
}
