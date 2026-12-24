// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import org.lemma.browser.agent.watch.MarkType
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineWords

/** Two round-ended strokes follow the same path. Target geometry is supplied only for an eligible box. */
internal fun penStroke(context: Context, canvas: Canvas, kind: MarkType, bounds: RectF, panelTop: Float) {
    val unit = context.resources.displayMetrics.density
    val line = Path()
    when (kind) {
        MarkType.BOX -> {
            val box = RectF(bounds).apply { inset(-6 * unit, -6 * unit) }
            val loop = Path().apply { addRoundRect(box, 24 * unit, 24 * unit, Path.Direction.CW) }
            val measure = PathMeasure(loop, true)
            measure.getSegment(0f, measure.length, line, true)
            measure.getSegment(0f, measure.length / 6, line, false)
        }
        MarkType.UNDERLINE -> {
            val offset = bounds.bottom + 6 * unit
            line.moveTo(bounds.left - 6 * unit, offset)
            line.cubicTo(bounds.left, offset + 6 * unit, bounds.right, offset - 6 * unit, bounds.right + 6 * unit, offset)
        }
        MarkType.ARROW -> {
            val x = bounds.centerX()
            val y = bounds.bottom + 10 * unit
            if (panelTop <= y + 18 * unit) return
            val side = if (x < canvas.width / 2) 1 else -1
            line.moveTo(canvas.width / 2f, panelTop)
            line.quadTo(x + side * 60 * unit, y + 80 * unit, x, y)
            line.lineTo(x + 3 * side * unit, y + 18 * unit)
            line.moveTo(x, y)
            line.lineTo(x + 18 * side * unit, y + 4 * unit)
        }
        else -> return
    }
    val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    brush.strokeWidth = 10 * unit
    brush.color = LineFill.bar.of(context)
    canvas.drawPath(line, brush)
    brush.strokeWidth = 5 * unit
    brush.color = LineWords.gold.of(context)
    canvas.drawPath(line, brush)
}
