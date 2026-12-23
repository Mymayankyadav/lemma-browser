// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import org.lemma.browser.core.R
import kotlin.math.abs

/** Text flows at word boundaries. Each editable phrase is one accessible choice. */
class LineSentence(context: Context, private val lineHeight: Float = 37f) : ViewGroup(context) {
    class Part(val words: String, val change: (() -> Unit)? = null)
    private val underline = Paint().apply {
        color = LineEdge.goldEdge.of(context)
        strokeWidth = context.lineDp(3).toFloat()
    }
    private val origins = mutableListOf<Pair<Int, Int>>()
    private var down: View? = null

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setParts(parts: List<Part>) {
        removeAllViews()
        contentDescription = parts.joinToString("") { it.words }
        parts.forEach { part ->
            val change = part.change
            val chunks = if (change != null) listOf(part.words)
                else Regex("""\s+|\S+""").findAll(part.words).map { it.value }.toList()
            for (chunk in chunks) {
                val type = LineType(22f, lineHeight, if (change == null) 400 else 660)
                addView(context.lineWords(chunk, type).apply {
                    if (change == null) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    else {
                        contentDescription = context.getString(R.string.line_change, chunk)
                        accessibilityDelegate = object : AccessibilityDelegate() {
                            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                                super.onInitializeAccessibilityNodeInfo(host, info)
                                info.className = Button::class.java.name
                            }
                        }
                        tap(LineWords.words, change)
                    }
                })
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        var x = 0
        var y = 0
        var high = 0
        origins.clear()
        for (i in 0 until childCount) {
            val child = getChildAt(i) as TextView
            child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + child.measuredWidth > width) {
                y += high
                high = 0
                x = 0
            }
            origins += x to y
            if (x != 0 || child.text.isNotBlank()) x += child.measuredWidth
            high = maxOf(high, child.measuredHeight)
        }
        setMeasuredDimension(width, resolveSize(y + high, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        origins.forEachIndexed { index, (x, y) ->
            val child = getChildAt(index)
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        for (i in 0 until childCount) {
            val choice = getChildAt(i) as TextView
            if (!choice.isClickable) continue
            val layout = choice.layout ?: continue
            for (line in 0 until layout.lineCount) {
                val y = choice.top + layout.getLineBaseline(line) + context.lineDp(6).toFloat()
                canvas.drawLine(choice.left + layout.getLineLeft(line), y, choice.left + layout.getLineRight(line), y, underline)
            }
        }
    }

    private fun nearest(x: Float, y: Float): View? = (0 until childCount).map { getChildAt(it) }
        .filter { it.isClickable && abs(x - (it.left + it.right) / 2f) <= maxOf(it.width, context.lineDp(48)) / 2f &&
            abs(y - (it.top + it.bottom) / 2f) <= maxOf(it.height, context.lineDp(48)) / 2f }
        .minByOrNull { abs(y - (it.top + it.bottom) / 2f) + abs(x - x.coerceIn(it.left.toFloat(), it.right.toFloat())) }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> down = nearest(event.x, event.y)
            MotionEvent.ACTION_UP -> {
                val target = down
                down = null
                if (target != null) {
                    if (nearest(event.x, event.y) === target) target.performClick()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> down = null
        }
        return down != null || super.dispatchTouchEvent(event)
    }
}
