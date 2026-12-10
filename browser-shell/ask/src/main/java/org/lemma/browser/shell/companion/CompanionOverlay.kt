// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import org.lemma.browser.agent.CompanionRect
import org.lemma.browser.shell.R
import kotlin.math.max
import kotlin.math.min

internal class CompanionOverlay(
    context: Context,
    private val map: PickerMap? = null,
    private val pick: ((PickerEntry?) -> Unit)? = null,
    private val draw: ((CompanionRect?) -> Unit)? = null,
) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.browser_menu_accent)
        style = Paint.Style.STROKE
        strokeWidth = context.dp(3).toFloat()
    }
    private var originX = 0f
    private var originY = 0f
    private var endX = 0f
    private var endY = 0f
    private var drawing = false

    init {
        isClickable = pick != null || draw != null
        if (isClickable) {
            contentDescription = context.getString(if (draw != null) R.string.companion_draw_hint else R.string.companion_pick_element)
        } else {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        map?.let { map ->
            if (map.width > 0 && map.height > 0) {
                val sx = width / map.width
                val sy = height / map.height
                for (entry in map.entries) {
                    val box = entry.rect
                    canvas.drawRect(box.left * sx, box.top * sy, box.right * sx, box.bottom * sy, stroke)
                }
            }
        }
        if (drawing) canvas.drawRect(min(originX, endX), min(originY, endY), max(originX, endX), max(originY, endY), stroke)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isClickable || width == 0 || height == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                originX = event.x.coerceIn(0f, width.toFloat())
                originY = event.y.coerceIn(0f, height.toFloat())
                endX = originX
                endY = originY
                drawing = draw != null
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                endX = event.x.coerceIn(0f, width.toFloat())
                endY = event.y.coerceIn(0f, height.toFloat())
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                if (draw != null) {
                    val lastX = event.x.coerceIn(0f, width.toFloat())
                    val lastY = event.y.coerceIn(0f, height.toFloat())
                    val rect = CompanionRect(min(originX, lastX) / width, min(originY, lastY) / height,
                        max(originX, lastX) / width, max(originY, lastY) / height)
                    draw.invoke(rect.takeIf { it.valid() && (it.right - it.left) * width >= context.dp(8) &&
                        (it.bottom - it.top) * height >= context.dp(8) })
                } else if (pick != null && map != null) {
                    val x = event.x * map.width / width
                    val y = event.y * map.height / height
                    val target = map.entries.filter { (it.rect.left..it.rect.right).contains(x) &&
                        (it.rect.top..it.rect.bottom).contains(y) }.minByOrNull { entry ->
                        (entry.rect.right - entry.rect.left) * (entry.rect.bottom - entry.rect.top)
                    }
                    pick.invoke(target)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                drawing = false
                draw?.invoke(null)
                pick?.invoke(null)
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
