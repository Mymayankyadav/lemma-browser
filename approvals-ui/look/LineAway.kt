// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Retains native rows for one transition; it never retains page pixels or changes the tab model. */
internal class LineAway(private val root: ViewGroup, private val viewport: View) : View.OnAttachStateChangeListener {
    private data class Frame(val view: View, val bounds: Rect, val height: Int, val words: Float,
                             val interrupted: Boolean, val fields: List<Pair<View, Drawable>>,
                             val loops: Float)
    private data class Words(val view: TextView, val colours: ColorStateList) {
        fun show(value: Float) {
            view.setTextColor(colours.withAlpha((Color.alpha(colours.defaultColor) * value).roundToInt()))
        }
    }

    private val clock = LineClock(root)
    private val ghosts = linkedMapOf<String, View>()
    private val resets = mutableListOf<() -> Unit>()
    private var animated = emptySet<String>()
    private var before = emptyMap<String, Frame>()
    private var changed = emptySet<String>()
    private var returning = false
    private var from: PointF? = null
    private var messageStart: Pair<Int, Float>? = null
    private var preDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var completion: (() -> Unit)? = null
    var running = false
        private set

    init { root.addOnAttachStateChangeListener(this) }

    fun begin(rows: Map<String, View>, changed: Set<String>, returning: Boolean, origin: View?, message: View?) {
        // Take the displayed values before ending the old clock. A reverse starts here, not at an endpoint.
        val captured = (rows + ghosts).mapNotNull { (key, view) ->
            frame(view, key in animated)?.let { key to it }
        }.toMap()
        val centre = origin?.let { frame(it, false) }?.bounds?.let {
            PointF(it.exactCenterX(), it.exactCenterY())
        }
        val oldMessage = message?.let { (it.layoutParams.height.takeIf { h -> h >= 0 } ?: it.height) to it.alpha }
        finish()
        before = captured
        this.changed = changed
        this.returning = returning
        from = centre
        messageStart = oldMessage
        running = true
    }

    fun play(rows: Map<String, View>, message: View?, done: () -> Unit) {
        if (!running) { done(); return }
        completion = done
        if (!root.isShown || !root.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            finish()
            return
        }
        if (!returning) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val listener = ViewTreeObserver.OnPreDrawListener {
            removePreDraw()
            if (running) start(rows, message)
            true
        }
        preDraw = listener
        root.viewTreeObserver.addOnPreDrawListener(listener)
        root.invalidate()
    }

    private fun start(rows: Map<String, View>, message: View?) {
        val moved = mutableListOf<(Float) -> Unit>()
        val heights = mutableListOf<(Float) -> Unit>()
        val words = mutableListOf<(Float) -> Unit>()
        val colours = mutableListOf<(Float) -> Unit>()
        val loops = mutableListOf<(Float) -> Unit>()
        animated = rows.keys + before.keys
        for ((key, view) in rows) {
            val target = frame(view, false) ?: continue
            val previous = before[key]
            val originalClip = view.clipBounds?.let(::Rect)
            val originalX = view.translationX
            val originalY = view.translationY
            resets += { view.translationX = originalX; view.translationY = originalY; view.clipBounds = originalClip }
            if (previous != null) {
                val dx = (previous.bounds.left - target.bounds.left).toFloat()
                val dy = (previous.bounds.top - target.bounds.top).toFloat()
                moved += { p -> view.translationX = originalX + dx * (1f - p); view.translationY = originalY + dy * (1f - p) }
            }
            if (returning && key in changed) {
                val startHeight = previous?.height ?: 0
                heights += { p -> view.clipBounds = Rect(0, 0, view.width, mix(startHeight, view.height, p)) }
                val text = wordViews(view)
                val startWords = if (previous?.interrupted == true) previous.words else 0f
                words += { p -> text.forEach { it.show(startWords + (1f - startWords) * p) } }
                resets += { text.forEach { it.view.setTextColor(it.colours) } }
                if (key.startsWith("g:")) {
                    val origin = from
                    if (origin != null) {
                        val start = if (previous?.interrupted == true)
                            (previous.fields.firstOrNull()?.second as? CircleField)?.amount ?: 1f else 0f
                        backgrounds(view, origin, start, colours)
                    }
                    for (drawable in loopDrawables(view)) {
                        val start = if (previous?.interrupted == true) previous.loops else 0f
                        loops += { p -> drawable.drawn = start + (1f - start) * p }
                        resets += { drawable.drawn = 1f }
                    }
                }
            }
        }
        if (!returning) for ((key, old) in before) {
            if (key !in changed || key in rows) continue
            val view = old.view
            (view.parent as? ViewGroup)?.removeView(view)
            root.overlay.add(view)
            view.translationX = 0f
            view.translationY = 0f
            view.layout(old.bounds.left, old.bounds.top, old.bounds.right, old.bounds.bottom)
            ghosts[key] = view
            // An interrupted reveal is still visible in the outgoing row until that row closes.
            for ((child, field) in old.fields) {
                val original = child.background
                child.background = field
                resets += { child.background = original }
            }
            for (drawable in loopDrawables(view)) {
                drawable.drawn = old.loops
                resets += { drawable.drawn = 1f }
            }
            val text = wordViews(view)
            words += { p -> text.forEach { it.show(old.words * (1f - p)) } }
            heights += { p ->
                val clip = Rect(0, 0, view.width, mix(old.height, 0, p))
                val bounds = bounds(viewport)
                if (!clip.intersect(bounds.left - old.bounds.left, bounds.top - old.bounds.top,
                        bounds.right - old.bounds.left, bounds.bottom - old.bounds.top)) clip.setEmpty()
                view.clipBounds = clip
            }
            resets += { text.forEach { it.view.setTextColor(it.colours) }; view.clipBounds = null }
        }
        val tracks = mutableListOf<Pair<String, (Float) -> Unit>>(
            "*" to { p -> moved.forEach { it(p) } },
            "ah" to { p -> heights.forEach { it(p) } },
            "aw.o" to { p -> words.forEach { it(p) } },
        )
        if (returning) {
            tracks += "af" to { p -> colours.forEach { it(p) } }
            tracks += "head.n" to { p -> loops.forEach { it(p) } }
        }
        if (message != null && message.parent != null) {
            val params = message.layoutParams
            val originalHeight = params.height
            val originalAlpha = message.alpha
            val fullHeight = message.height
            val startHeight = messageStart?.first ?: if (returning) fullHeight else 0
            val endHeight = if (returning) 0 else fullHeight
            val startAlpha = messageStart?.second ?: if (returning) originalAlpha else 0f
            val endAlpha = if (returning) 0f else originalAlpha
            tracks += "msg.h" to { p ->
                val height = mix(startHeight, endHeight, p)
                if (params.height != height) { params.height = height; message.layoutParams = params }
            }
            tracks += "msg.o" to { p -> message.alpha = startAlpha + (endAlpha - startAlpha) * p }
            resets += { params.height = originalHeight; message.layoutParams = params; message.alpha = originalAlpha }
        }
        tracks.forEach { it.second(0f) }
        clock.play(if (returning) "away.back" else "away.goes", *tracks.toTypedArray(), done = ::finish)
    }

    fun finish() {
        removePreDraw()
        clock.cancel()
        ghosts.values.forEach { root.overlay.remove(it) }
        ghosts.clear()
        resets.asReversed().forEach { it() }
        resets.clear()
        before = emptyMap()
        animated = emptySet()
        running = false
        val done = completion
        completion = null
        done?.invoke()
    }

    private fun removePreDraw() {
        preDraw?.let { if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(it) }
        preDraw = null
    }

    private fun frame(view: View, interrupted: Boolean): Frame? {
        if (!view.isLaidOut || view.width <= 0 || view.height <= 0) return null
        if (!view.getLocalVisibleRect(Rect())) return null
        val bounds = bounds(view)
        val opacity = wordViews(view).minOfOrNull { Color.alpha(it.view.currentTextColor) / 255f } ?: 1f
        val fields = buildList<Pair<View, Drawable>> {
            fun visit(child: View) {
                (child.background as? CircleField)?.let { add(child to it) }
                if (child is ViewGroup) for (i in 0 until child.childCount) visit(child.getChildAt(i))
            }
            visit(view)
        }
        return Frame(view, bounds, view.clipBounds?.bottom ?: view.height, opacity, interrupted,
            fields, loopDrawables(view).firstOrNull()?.drawn ?: 1f)
    }

    private fun bounds(view: View): Rect {
        val base = IntArray(2).also(root::getLocationInWindow)
        val at = IntArray(2).also(view::getLocationInWindow)
        return Rect(at[0] - base[0], at[1] - base[1], at[0] - base[0] + view.width, at[1] - base[1] + view.height)
    }

    private fun wordViews(view: View): List<Words> = buildList {
        fun visit(child: View) {
            if (child is TextView) add(Words(child, child.textColors))
            if (child is ViewGroup) for (i in 0 until child.childCount) visit(child.getChildAt(i))
        }
        visit(view)
    }

    private fun loopDrawables(view: View): List<LineLoopsDrawable> = buildList {
        fun visit(child: View) {
            if (child is ImageView) (child.drawable as? LineLoopsDrawable)?.let(::add)
            if (child is ViewGroup) for (i in 0 until child.childCount) visit(child.getChildAt(i))
        }
        visit(view)
    }

    private fun backgrounds(view: View, origin: PointF, start: Float,
                            updates: MutableList<(Float) -> Unit>) {
        fun visit(child: View) {
            child.background?.let { original ->
                val reveal = CircleField(original) {
                    val at = bounds(child)
                    PointF(origin.x - at.left, origin.y - at.top)
                }
                child.background = reveal
                updates += { reveal.amount = start + (1f - start) * it; child.invalidate() }
                resets += { child.background = original }
            }
            if (child is ViewGroup) for (i in 0 until child.childCount) {
                val next = child.getChildAt(i)
                visit(next)
            }
        }
        visit(view)
    }

    private class CircleField(private val original: Drawable, private val centre: () -> PointF) : Drawable() {
        var amount = 0f
        private val circle = Path()
        override fun draw(canvas: Canvas) {
            original.bounds = bounds
            val origin = centre()
            val x = origin.x
            val y = origin.y
            val radius = maxOf(hypot(x, y), hypot(bounds.width() - x, y),
                hypot(x, bounds.height() - y), hypot(bounds.width() - x, bounds.height() - y)) * amount
            circle.rewind()
            circle.addCircle(x, y, radius, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(circle)
            original.draw(canvas)
            canvas.restoreToCount(save)
        }
        override fun setAlpha(alpha: Int) { original.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { original.colorFilter = filter }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun mix(start: Int, end: Int, value: Float) = (start + (end - start) * value).roundToInt().coerceAtLeast(0)
    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = finish()
}
