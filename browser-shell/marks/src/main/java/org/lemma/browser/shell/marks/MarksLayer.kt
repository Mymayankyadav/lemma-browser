// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import org.lemma.browser.agent.watch.MarkType
import org.lemma.browser.agent.watch.MarksPresentation
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.PageMark
import org.lemma.browser.shell.R

internal class MarksLayer(
    context: Context,
    private val presentation: (drawing: Boolean) -> MarksPresentation,
    private val surface: () -> PageBox?,
    private val activate: (PageMark) -> Unit,
    private val focusChanged: () -> Unit,
) : View(context) {
    private data class HitRegion(val mark: PageMark, val area: PageBox)

    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var painted = emptyList<HitRegion>()
    private var tapped: HitRegion? = null

    init {
        id = R.id.b35_marks_layer
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        focusChanged()
    }

    fun updateVisibility(hasMarks: Boolean) {
        alpha = if (hasMarks) 1f else 0f
        // An alpha-zero layer can skip onDraw. Retire the old shield after that frame,
        // so an erased mark does not keep intercepting the owner's taps.
        if (!hasMarks && painted.isNotEmpty()) postOnAnimation {
            if (alpha == 0f) painted = emptyList()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val visible = presentation(true)
        val viewport = visible.viewport
        val area = surface()
        if (viewport == null || area == null) {
            painted = emptyList()
            return
        }
        val regions = (visible.visible + listOfNotNull(visible.outline)).map {
            HitRegion(it.mark, viewport.project(it.bounds, area))
        }
        val save = canvas.save()
        canvas.clipRect(area.rect())
        for ((mark, bounds) in regions) {
            paintMark(canvas, mark, bounds.rect())
        }
        canvas.restoreToCount(save)
        if (visible.outline != null) postInvalidateDelayed(1_000)
        painted = regions.mapNotNull { region ->
            region.area.intersect(area)?.let { region.copy(area = it) }
        }
    }

    private fun paintMark(canvas: Canvas, mark: PageMark, box: RectF) {
        if (mark.type in setOf(MarkType.BOX, MarkType.UNDERLINE, MarkType.ARROW) &&
            org.lemma.browser.shell.omnibox.BrowserChromePreferences(context).lineLook) {
            penStroke(context, canvas, mark.type, box, height.toFloat())
            return
        }
        val density = resources.displayMetrics.density
        val tokens = marksColors(context)
        val save = canvas.save()
        canvas.clipRect(box)
        paint.color = tokens.trustAi.toInt()
        paint.strokeWidth = minOf(2 * density, box.width() / 3, box.height() / 3)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        val inset = paint.strokeWidth / 2
        when (mark.type) {
            MarkType.BOX -> canvas.drawRect(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset, paint)
            MarkType.UNDERLINE -> canvas.drawLine(box.left + inset, box.bottom - inset, box.right - inset, box.bottom - inset, paint)
            MarkType.ARROW -> {
                val tip = box.right - inset
                val arm = minOf(8 * density, box.width() / 3, box.height() / 2 - inset)
                canvas.drawLine(box.left + inset, box.centerY(), tip, box.centerY(), paint)
                canvas.drawLine(tip - arm, box.centerY() - arm, tip, box.centerY(), paint)
                canvas.drawLine(tip - arm, box.centerY() + arm, tip, box.centerY(), paint)
            }
            MarkType.PIN -> {
                val radius = minOf(14 * density, box.width() / 2, box.height() / 2)
                val center = box.left + radius
                paint.style = Paint.Style.FILL
                canvas.drawCircle(center, box.centerY(), radius, paint)
                paint.color = tokens.surfaceRaised.toInt()
                paint.textSize = radius
                val number = mark.number.toString()
                if (paint.measureText(number) > radius * 1.6f) {
                    paint.textSize *= radius * 1.6f / paint.measureText(number)
                }
                canvas.drawText(number, center - paint.measureText(number) / 2,
                    box.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
            }
            MarkType.LABEL -> {
                paint.style = Paint.Style.FILL
                paint.textSize = minOf(16 * density, box.height() * 0.8f)
                val text = TextUtils.ellipsize(mark.label.orEmpty(), paint, box.width(), TextUtils.TruncateAt.END)
                canvas.drawText(text.toString(), box.left,
                    box.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
        canvas.restoreToCount(save)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Even a stale mark still on the display must shield the corresponding page tap.
                val shown = painted.asReversed().firstOrNull { it.area.hit(event.x, event.y) } ?: return false
                tapped = shown.takeIf { currentHit(event.x, event.y) == it }
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP -> {
                val shown = tapped
                tapped = null
                if (shown != null && shown in painted && shown == currentHit(event.x, event.y)) {
                    performClick()
                    activate(shown.mark)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tapped = null
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun currentHit(x: Float, y: Float): HitRegion? {
        val state = presentation(false)
        val viewport = state.viewport ?: return null
        val area = surface() ?: return null
        if (!area.hit(x, y)) return null
        return (state.visible + listOfNotNull(state.outline)).asReversed().firstNotNullOfOrNull { item ->
            val target = viewport.project(item.bounds, area).intersect(area)
            target?.takeIf { it.hit(x, y) }?.let { HitRegion(item.mark, it) }
        }
    }

    private fun PageBox.hit(x: Float, y: Float): Boolean =
        x.toDouble() in left..right && y.toDouble() in top..bottom
}
