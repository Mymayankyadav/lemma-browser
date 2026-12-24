// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.RectF
import android.text.InputFilter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.v12AlertSheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Chip
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

internal class DrawOverlay(
    context: Context,
    private val ownerGesture: (MotionEvent) -> Unit,
    private val gestureStarted: () -> Unit,
    private val gestureEnded: (DrawOverlay) -> Unit,
    private val cancel: () -> Unit,
    private val ask: (RedactedDrawingFrame, List<DrawingStroke>) -> Unit,
    /** B45: the page viewport before the frozen frame is there; null while the page cannot be mapped. */
    private val liveViewport: () -> PageBox? = { null },
    /** B45: Ask was tapped before the frame arrived; capture again and finish when it is there. */
    private val awaitFrame: () -> Unit = {},
    private val retry: () -> Unit = {},
) : FrameLayout(context), AutoCloseable {
    private val v12 = BrowserChromePreferences(context).v12Look
    private val line = BrowserChromePreferences(context).lineLook
    private var lineTools: LineDrawTools? = null
    private val palette = V12Tokens.palette(context)
    private val gate = DrawAskGate()
    private var inkBox: PageBox? = null
    private var wait: DrawWait? = DrawWait.CAPTURING
    private var failed = false
    private var moved = false
    /** A two-finger gesture moved the page: the live viewport is not the one the ink was drawn in until a new frame is there. */
    private var stale = false
    private val status = TextView(context).apply {
        id = R.id.b45_draw_status
        if (v12) v12Text(palette.muted, 13f) else setTextSize(13f)
        setPadding(context.v12Px(12), context.v12Px(4), context.v12Px(12), context.v12Px(4))
        gravity = Gravity.CENTER_VERTICAL
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val retryButton: Button = action(R.string.b45_draw_retry) {
        failed = false
        moved = false
        wait = DrawWait.CAPTURING
        redraw()
        retry()
    }.apply {
        visibility = View.GONE
        if (v12) v12Button(palette, V12ButtonKind.OUTLINED)
    }
    private val history = DrawingHistory()
    private val density = resources.displayMetrics.density
    private val penColors = listOf(0xffa8476d.toInt(), 0xff007e73.toInt(), 0xff292829.toInt())
    private var color = if (line) LineDrawTools.palette.first() else penColors.first()
    private var tool = DrawingTool.PEN
    private var frame: RedactedDrawingFrame? = null
    private var gesture: MotionEvent? = null
    private var suppressInk = false
    private var labelDialog: android.app.Dialog? = null
    private val points = mutableListOf<DrawPoint>()
    private val erased = mutableSetOf<DrawingStroke>()
    private val toolButtons = linkedMapOf<Button, Pair<DrawingTool, Int?>>()

    private val askButton = action(R.string.b35_ask) {
        val ready = frame
        when (gate.tap(ready != null, inkOnPage())) {
            AskTap.ASK_NOW -> ask(checkNotNull(ready), history.strokes)
            AskTap.WAIT_FOR_FRAME -> {
                failed = false
                moved = false
                redraw()
                awaitFrame()
            }
            AskTap.NOTHING -> Unit
        }
    }.apply { id = R.id.b45_draw_ask }
    private val undoButton = action(R.string.b35_undo) {
        history.undo()
        redraw()
    }
    private val pad: View = object : View(context) {
        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val imageArea = Rect()

        override fun onDraw(canvas: Canvas) {
            val frozen = frame
            if (frozen != null) {
                imageArea.set(0, 0, width, height)
                canvas.drawBitmap(frozen.pixels, null, imageArea, bitmapPaint)
            }
            val page = currentViewport() ?: return
            val finished = history.strokes.filterNot(erased::contains)
            paintStrokes(canvas, finished + listOfNotNull(stroke()), page, size())
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            handleTouch(event)
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    init {
        id = R.id.b35_drawing_overlay
        addView(pad, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val cancelButton = action(R.string.b35_cancel, cancel).apply { id = R.id.b45_draw_cancel }
        if (line) {
            val strip = LineDrawTools(context, status, retryButton, cancelButton, askButton,
                undo = { history.undo(); redraw() },
                choose = { tool = it; redraw() },
                ink = { color = it; redraw() })
            lineTools = strip
            addView(strip, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        } else {
            val tools = LinearLayout(context)
            selector(tools, R.string.b35_pen_rose, DrawingTool.PEN, penColors[0])
            selector(tools, R.string.b35_pen_teal, DrawingTool.PEN, penColors[1])
            selector(tools, R.string.b35_pen_ink, DrawingTool.PEN, penColors[2])
            selector(tools, R.string.b35_highlighter, DrawingTool.HIGHLIGHTER)
            selector(tools, R.string.b35_box, DrawingTool.BOX)
            selector(tools, R.string.b35_arrow, DrawingTool.ARROW)
            selector(tools, R.string.b35_text, DrawingTool.TEXT)
            selector(tools, R.string.b35_eraser, DrawingTool.ERASER)
            tools.addView(undoButton)
            val scrollTools = HorizontalScrollView(context).apply {
                isFillViewport = false
                isHorizontalScrollBarEnabled = false
                addView(tools)
            }
            val strip = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(if (v12) palette.surface else marksColors(context).surfaceRaised.toInt())
                addView(scrollTools, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                val actions = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(retryButton)
                    addView(cancelButton)
                    addView(askButton)
                }
                addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (v12) {
                    setPadding(context.v12Px(8), context.v12Px(4), context.v12Px(8), context.v12Px(8))
                    tools.setPadding(0, 0, 0, context.v12Px(4))
                    cancelButton.v12Button(palette, V12ButtonKind.OUTLINED)
                    askButton.v12Button(palette, V12ButtonKind.PRIMARY)
                    (cancelButton.layoutParams as LinearLayout.LayoutParams).marginStart = context.v12Px(8)
                    (askButton.layoutParams as LinearLayout.LayoutParams).marginStart = context.v12Px(8)
                }
            }
            addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
        }
        redraw()
    }

    fun showFrame(next: RedactedDrawingFrame?) {
        if (frame !== next) {
            frame?.close()
            frame = next
        }
        if (next != null) {
            stale = false
            failed = false
            wait = null
            when (gate.frameArrived(inkBox, next.page.viewport)) {
                FrameArrival.ASK_NOW -> {
                    redraw()
                    ask(next, history.strokes)
                    return
                }
                FrameArrival.PAGE_MOVED -> moved = true
                FrameArrival.SHOWN -> Unit
            }
        }
        redraw()
    }

    /** The page is not readable yet (or not settled): say so on the toolbar while the owner can already draw. */
    fun waiting(reason: DrawWait) {
        if (frame != null) return
        wait = reason
        redraw()
    }

    /** The capture ran out of attempts. The strokes stay; Ask or Try again captures once more. */
    fun captureFailed() {
        gate.failed()
        failed = true
        redraw()
    }

    private fun currentViewport(): PageBox? = inkViewport(frame?.page?.viewport, if (stale) null else liveViewport())

    private fun inkOnPage(): Boolean {
        val viewport = currentViewport() ?: return false
        return history.strokes.any { it.bounds.intersects(viewport) }
    }

    private fun action(label: Int, callback: () -> Unit) = Button(context).apply {
        setText(label)
        isAllCaps = false
        setOnClickListener { callback() }
    }

    private fun selector(row: LinearLayout, label: Int, select: DrawingTool, pen: Int? = null) {
        val button = action(label) {
            tool = select
            if (pen != null) color = pen
            redraw()
        }
        if (pen != null && !v12) button.setTextColor(pen)
        toolButtons[button] = select to pen
        row.addView(button)
        if (v12) styleTool(button, on = false, pen = pen)
    }

    private fun styleTool(button: Button, on: Boolean, pen: Int?) {
        button.v12Chip(palette, on)
        if (pen != null) {
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pen)
                setSize(context.v12Px(12), context.v12Px(12))
            }
            dot.setBounds(0, 0, context.v12Px(12), context.v12Px(12))
            button.setCompoundDrawablesRelative(dot, null, null, null)
        }
    }

    private fun redraw() {
        askButton.isEnabled = askEnabled(inkOnPage(), gate.awaiting)
        lineTools?.select(tool, color)
        if (line) askButton.alpha = if (askButton.isEnabled) 1f else .55f
        for ((button, choice) in toolButtons) {
            val selected = choice.first == tool && (choice.second == null || choice.second == color)
            button.isSelected = selected
            if (v12) styleTool(button, selected, choice.second)
            else button.setBackgroundColor(if (selected) marksColors(context).selectionSubtle.toInt() else Color.TRANSPARENT)
        }
        val message = when {
            moved -> R.string.b45_draw_moved
            failed -> R.string.b45_draw_failed
            gate.awaiting -> R.string.b45_draw_asking
            frame == null -> wait?.message
            else -> null
        }
        status.text = message?.let(context::getString).orEmpty()
        status.visibility = if (message == null) View.GONE else View.VISIBLE
        retryButton.visibility = if (failed || moved) View.VISIBLE else View.GONE
        pad.invalidate()
    }

    private fun handleTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pad.parent.requestDisallowInterceptTouchEvent(true)
                suppressInk = false
                points.clear()
                erased.clear()
                sample(event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                points.clear()
                erased.clear()
                suppressInk = true
                if (gesture == null) beginGesture(event)
                else sendGesture(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (gesture != null) sendGesture(event)
                else if (!suppressInk) {
                    for (i in 0 until event.historySize) sample(event.getHistoricalX(i), event.getHistoricalY(i))
                    sample(event.x, event.y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount > 2 && gesture != null) sendGesture(event)
                else endGesture()
            }
            MotionEvent.ACTION_UP -> {
                if (!suppressInk) {
                    sample(event.x, event.y)
                    when (tool) {
                        DrawingTool.ERASER -> history.erase(erased)
                        DrawingTool.TEXT -> points.lastOrNull()?.let(::labelAt)
                        else -> stroke()?.let(history::add)
                    }
                    pad.performClick()
                }
                discardPending()
            }
            MotionEvent.ACTION_CANCEL -> discardPending()
        }
        redraw()
    }

    private fun sample(x: Float, y: Float) {
        val viewport = currentViewport() ?: return
        if (pad.width <= 0 || pad.height <= 0) return
        if (history.strokes.isEmpty() && points.isEmpty()) inkBox = viewport
        val point = DrawPoint(viewport.left + x.coerceIn(0f, pad.width.toFloat()) / pad.width * viewport.width,
            viewport.top + y.coerceIn(0f, pad.height.toFloat()) / pad.height * viewport.height)
        if (tool == DrawingTool.ERASER) {
            val radius = viewport.width / pad.width * density * 12
            val region = PageBox(point.x - radius, point.y - radius, point.x + radius, point.y + radius)
            erased.addAll(history.strokes.filter { it.touches(region) })
        } else if (points.isEmpty() || points.last().distance(point) > 0.1) {
            if (points.size == 2048) points.removeAt(points.lastIndex)
            points.add(point)
        }
    }

    private fun stroke(): DrawingStroke? {
        val viewport = currentViewport() ?: return null
        if (points.isEmpty() || pad.width <= 0 || tool in setOf(DrawingTool.TEXT, DrawingTool.ERASER)) return null
        val strokeWidth = viewport.width / pad.width * density
        val width = strokeWidth * if (tool == DrawingTool.HIGHLIGHTER) 14 else 3
        val ink = if (tool == DrawingTool.HIGHLIGHTER) {
            if (line) (color and 0xffffff) or 0x66000000 else 0x66edc742
        } else color
        val path = if (tool == DrawingTool.BOX || tool == DrawingTool.ARROW) listOf(points.first(), points.last()) else points.toList()
        return DrawingStroke(tool, path, width, ink)
    }

    private fun labelAt(point: DrawPoint) {
        val viewport = currentViewport() ?: return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16 * density }
        val input = EditText(context).apply {
            setSingleLine(true)
            setHint(R.string.b35_text)
            filters = arrayOf(InputFilter.LengthFilter(80))
        }
        fun add() {
            val label = input.text.toString().trim()
            if (label.isNotEmpty()) {
                val ratio = viewport.width / pad.width.coerceAtLeast(1)
                val labelWidth = minOf(viewport.width, (paint.measureText(label) + 8 * density) * ratio)
                val labelHeight = 22 * density * ratio
                val left = minOf(point.x, viewport.right - labelWidth)
                val top = minOf(point.y, viewport.bottom - labelHeight)
                val bounds = PageBox(left, top, left + labelWidth, top + labelHeight)
                history.add(DrawingStroke(DrawingTool.TEXT, listOf(point), labelHeight, color, label, bounds))
                redraw()
            }
        }
        val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()
        // B45: the v12 look asks for the label in a v12 sheet.
        labelDialog = if (v12 && activity != null) {
            v12AlertSheet(activity, context.getString(R.string.b35_text), view = input,
                positive = context.getString(R.string.b35_add_label) to ::add, negative = context.getString(R.string.b35_cancel))
        } else {
            AlertDialog.Builder(context)
                .setTitle(R.string.b35_text)
                .setView(input)
                .setNegativeButton(R.string.b35_cancel, null)
                .setPositiveButton(R.string.b35_add_label) { _, _ -> add() }.create()
        }.apply {
            setOnDismissListener { labelDialog = null }
            show()
        }
    }

    /** Forward only a multi-finger gesture. Cancel it as soon as only one finger would remain. */
    private fun beginGesture(event: MotionEvent) {
        gestureStarted()
        stale = true
        showFrame(null)
        val first = if (event.actionIndex == 0) 1 else 0
        val property = MotionEvent.PointerProperties().also { event.getPointerProperties(first, it) }
        val coord = MotionEvent.PointerCoords().also { event.getPointerCoords(first, it) }
        val down = MotionEvent.obtain(event.downTime, event.eventTime, MotionEvent.ACTION_DOWN, 1,
            arrayOf(property), arrayOf(coord), event.metaState, event.buttonState, event.xPrecision,
            event.yPrecision, event.deviceId, event.edgeFlags, event.source, event.flags)
        try {
            ownerGesture(down)
        } finally {
            down.recycle()
        }
        sendGesture(event)
    }

    private fun sendGesture(event: MotionEvent) {
        gesture?.recycle()
        gesture = MotionEvent.obtainNoHistory(event)
        ownerGesture(event)
    }

    private fun endGesture() {
        val last = gesture ?: return
        gesture = null
        try {
            last.action = MotionEvent.ACTION_CANCEL
            ownerGesture(last)
        } finally {
            last.recycle()
        }
        gestureEnded(this)
    }

    private fun discardPending() {
        endGesture()
        points.clear()
        erased.clear()
    }

    private fun size() = PageBox(0.0, 0.0, pad.width.toDouble(), pad.height.toDouble())

    override fun close() {
        labelDialog?.dismiss()
        discardPending()
        showFrame(null)
    }
}

internal fun paintStrokes(canvas: Canvas, strokes: List<DrawingStroke>, viewport: PageBox, size: PageBox) {
    val scaleX = size.width / viewport.width
    val scaleY = size.height / viewport.height
    fun x(point: DrawPoint) = ((point.x - viewport.left) * scaleX).toFloat()
    fun y(point: DrawPoint) = ((point.y - viewport.top) * scaleY).toFloat()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    for (stroke in strokes) {
        if (!stroke.bounds.intersects(viewport)) continue
        val first = stroke.points.first()
        val last = stroke.points.last()
        paint.color = stroke.color
        paint.strokeWidth = (stroke.width * scaleX).toFloat().coerceAtLeast(1f)
        paint.style = Paint.Style.STROKE
        when (stroke.tool) {
            DrawingTool.BOX -> {
                val bounds = viewport.project(stroke.bounds.inset(stroke.width / 2), size).rect()
                canvas.drawRect(bounds, paint)
            }
            DrawingTool.ARROW -> {
                canvas.drawLine(x(first), y(first), x(last), y(last), paint)
                for (wing in stroke.arrowWings()) canvas.drawLine(x(last), y(last), x(wing), y(wing), paint)
            }
            DrawingTool.TEXT -> {
                val box = viewport.project(stroke.bounds, size).rect()
                val saved = canvas.save()
                canvas.clipRect(box)
                paint.style = Paint.Style.FILL
                paint.textSize = box.height() * 0.73f
                canvas.drawText(stroke.label.orEmpty(), box.left + box.height() * 0.18f,
                    box.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
                canvas.restoreToCount(saved)
            }
            DrawingTool.PEN, DrawingTool.HIGHLIGHTER -> {
                if (stroke.points.size == 1) canvas.drawPoint(x(first), y(first), paint)
                else canvas.drawPath(Path().apply {
                    moveTo(x(first), y(first))
                    for (point in stroke.points.drop(1)) lineTo(x(point), y(point))
                }, paint)
            }
            DrawingTool.ERASER -> Unit
        }
    }
}

internal fun PageBox.rect() = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

internal fun marksColors(context: Context) =
    if (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES) LemmaTokens.warmGraphite
    else LemmaTokens.warmPaper
