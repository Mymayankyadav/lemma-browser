// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.shell.marks.DrawPoint
import org.lemma.browser.shell.marks.DrawingHistory
import org.lemma.browser.shell.marks.DrawingStroke
import org.lemma.browser.shell.marks.DrawingTool
import org.lemma.browser.shell.marks.LineDrawTools
import org.lemma.browser.shell.marks.paintStrokes
import kotlin.math.abs
import kotlin.math.roundToInt

/** Editing works entirely on the proved copy. In particular Undo cannot remove a required mask. */
internal class ShotEditor(context: Context, private val label: (DrawPoint) -> Unit) : View(context) {
    var tool: DrawingTool? = null
    var colour = LineDrawTools.palette.first()
    private var source: Bitmap? = null
    private var preview: Bitmap? = null
    private val destination = RectF()
    private var factor = 1f
    private var history = DrawingHistory()
    private val points = mutableListOf<DrawPoint>()
    private val crop = Rect()
    private var framed = false
    private var dragX = 0
    private var dragY = 0
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = LineFill.marigold.of(context)
        strokeWidth = context.lineDp(3).toFloat()
        style = Paint.Style.STROKE
    }
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint().apply { color = Color.BLACK; alpha = 148 }

    fun replace(image: Bitmap?, part: Boolean) {
        if (preview !== source) preview?.recycle()
        source?.recycle()
        source = image
        preview = null
        framed = part
        history = DrawingHistory()
        points.clear()
        if (image != null) {
            crop.set(0, 0, image.width, image.height)
            if (part) crop.inset(image.width / 12, image.height / 5)
        }
        invalidate()
    }

    fun undo() {
        history.undo()
        invalidate()
    }

    fun text(point: DrawPoint, value: String) {
        val bitmap = source ?: return
        val size = context.lineDp(25) / factor.toDouble()
        val right = (point.x + size * (1 + value.length * .65)).coerceAtMost(bitmap.width.toDouble())
        val bottom = (point.y + size).coerceAtMost(bitmap.height.toDouble())
        if (value.isBlank() || right <= point.x || bottom <= point.y) return
        history.add(DrawingStroke(DrawingTool.TEXT, listOf(point), size, colour, value,
            PageBox(point.x, point.y, right, bottom)))
        invalidate()
    }

    fun output(): Bitmap? {
        val bitmap = source ?: return null
        if (crop.isEmpty) return null
        val image = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
        Canvas(image).apply {
            drawBitmap(bitmap, crop, Rect(0, 0, image.width, image.height), null)
            translate(-crop.left.toFloat(), -crop.top.toFloat())
            paintEdits(this, bitmap)
        }
        return image
    }

    private fun stroke(): DrawingStroke {
        val width = context.lineDp(when (tool) {
            null -> 25
            DrawingTool.HIGHLIGHTER -> 16
            else -> 3
        }) / factor.toDouble()
        return DrawingStroke(tool ?: DrawingTool.PEN, points.toList(), width,
            if (tool == null) Color.BLACK else colour)
    }

    private fun paintEdits(canvas: Canvas, bitmap: Bitmap) {
        val area = PageBox(0.0, 0.0, bitmap.width.toDouble(), bitmap.height.toDouble())
        paintStrokes(canvas, history.strokes, area, area)
        if (points.size > 1 && dragX == 0 && dragY == 0 && tool != DrawingTool.TEXT && tool != DrawingTool.ERASER) {
            paintStrokes(canvas, listOf(stroke()), area, area)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val image = source ?: return
        if (width == 0 || height == 0) return
        factor = minOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val insetX = (width - image.width * factor) / 2
        val insetY = (height - image.height * factor) / 2
        destination.set(insetX, insetY, width - insetX, height - insetY)
        // A long picture can exceed the hardware canvas's maximum texture size.
        val shown = preview ?: Bitmap.createScaledBitmap(image,
            destination.width().roundToInt().coerceAtLeast(1), destination.height().roundToInt().coerceAtLeast(1),
            true).also { preview = it }
        canvas.drawBitmap(shown, null, destination, imagePaint)
        val saved = canvas.save()
        canvas.translate(insetX, insetY)
        canvas.scale(factor, factor)
        canvas.clipRect(0, 0, image.width, image.height)
        paintEdits(canvas, image)
        if (framed) {
            val outside = canvas.save()
            canvas.clipOutRect(crop)
            canvas.drawPaint(shade)
            canvas.restoreToCount(outside)
            framePaint.strokeWidth = context.lineDp(3) / factor
            canvas.drawRect(crop, framePaint)
            val half = context.lineDp(26) / factor
            val radius = context.lineDp(12) / factor
            val x = crop.exactCenterX()
            framePaint.style = Paint.Style.FILL
            for (y in listOf(crop.top, crop.bottom)) {
                canvas.drawRoundRect(x - half, y - radius, x + half, y + radius, radius, radius, framePaint)
            }
            framePaint.style = Paint.Style.STROKE
        }
        canvas.restoreToCount(saved)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val image = source ?: return false
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.pointerCount != 1) {
            points.clear()
            invalidate()
            return true
        }
        val x = ((event.x - destination.left) / factor).coerceIn(0f, image.width.toFloat())
        val y = ((event.y - destination.top) / factor).coerceIn(0f, image.height.toFloat())
        val point = DrawPoint(x.toDouble(), y.toDouble())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!destination.contains(event.x, event.y)) return false
                points.clear()
                val edge = context.lineDp(20) / factor
                fun handle(at: Float, start: Int, end: Int) = when {
                    !framed || tool != null -> 0
                    abs(at - start) <= edge -> -1
                    abs(at - end) <= edge -> 1
                    else -> 0
                }
                dragX = handle(x, crop.left, crop.right)
                dragY = handle(y, crop.top, crop.bottom)
                points.add(point)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (points.isEmpty()) return true
                if (points.size < 2048) points.add(point)
                when (dragX) {
                    -1 -> crop.left = minOf(x.roundToInt(), crop.right - 1)
                    1 -> crop.right = maxOf(x.roundToInt(), crop.left + 1)
                }
                when (dragY) {
                    -1 -> crop.top = minOf(y.roundToInt(), crop.bottom - 1)
                    1 -> crop.bottom = maxOf(y.roundToInt(), crop.top + 1)
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (dragX == 0 && dragY == 0) when (tool) {
                        DrawingTool.TEXT -> label(point)
                        DrawingTool.ERASER -> {
                            val eraser = stroke().bounds.inset(-context.lineDp(6) / factor.toDouble())
                            history.erase(history.strokes.filter { it.touches(eraser) }.toSet())
                        }
                        else -> history.add(stroke())
                    }
                    points.clear()
                    performClick()
                }
            }
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
