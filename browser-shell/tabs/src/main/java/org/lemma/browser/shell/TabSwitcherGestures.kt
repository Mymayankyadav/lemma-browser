// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ScrollView
import kotlin.math.abs

internal class TabSwitcherGestures(context: Context) : ScrollView(context) {
    data class Card(
        val view: View,
        val key: String,
        val tabId: String?,
        val groupId: String? = null,
        val trailingControl: View? = null,
        val menuAnchor: View? = null,
    )

    interface Actions {
        fun menu(source: Card)
        fun close(source: Card)
        fun reorder(source: Card, target: Card)
        fun group(source: Card, target: Card)
        fun idle()
    }

    private enum class Mode { PRESS, SWIPE, HOLD, DRAG }
    var actions: Actions? = null
    var canUseGestures = true
    var canGroup = true
    val cards = mutableListOf<Card>()
    private val dwell = TabDragDwell()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val autoScrollMargin = 48 * resources.displayMetrics.density
    private var source: Card? = null
    private var target: Card? = null
    private var mode: Mode? = null
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var x = 0f
    private var y = 0f
    private var ignoreUntilUp = false
    private val position = IntArray(2)

    val isTracking: Boolean get() = source != null

    private val longPress = Runnable {
        if (mode == Mode.PRESS) {
            mode = Mode.HOLD
            cancelChild(x, y)
            parent.requestDisallowInterceptTouchEvent(true)
        }
    }
    private val finishDwell = Runnable { finishGroupIfReady() }
    private val scrollWhileDragging = Runnable { scrollDrag() }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        x = event.rawX
        y = event.rawY
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            reset()
            ignoreUntilUp = false
            if (canUseGestures) {
                source = cards.firstOrNull {
                    it.menuAnchor != null && it.view.contains(x, y) && it.trailingControl?.contains(x, y) != true
                }
                if (source != null) {
                    downTime = event.downTime
                    downX = x
                    downY = y
                    mode = Mode.PRESS
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
            }
            return super.dispatchTouchEvent(event)
        }
        if (ignoreUntilUp) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                ignoreUntilUp = false
            }
            return true
        }
        val card = source ?: return super.dispatchTouchEvent(event)
        return when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> move(event, card)
            MotionEvent.ACTION_UP -> release(event, card)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                val pressed = mode == Mode.PRESS
                reset()
                actions?.idle()
                if (pressed) super.dispatchTouchEvent(event) else true
            }
            else -> mode != Mode.PRESS || super.dispatchTouchEvent(event)
        }
    }

    private fun move(event: MotionEvent, card: Card): Boolean {
        val dx = x - downX
        val dy = y - downY
        if (mode == Mode.PRESS && (abs(dx) > slop || abs(dy) > slop)) {
            removeCallbacks(longPress)
            if (abs(dx) > abs(dy) * 1.2f) {
                mode = Mode.SWIPE
                cancelChild(x, y)
                parent.requestDisallowInterceptTouchEvent(true)
            } else {
                reset()
                actions?.idle()
                return super.dispatchTouchEvent(event)
            }
        }
        if (mode == Mode.HOLD && (abs(dx) > slop || abs(dy) > slop)) {
            mode = Mode.DRAG
            card.view.translationZ = 8 * resources.displayMetrics.density
            post(scrollWhileDragging)
        }
        when (mode) {
            Mode.SWIPE -> {
                card.view.translationX = dx
                card.view.alpha = 1f - (abs(dx) / maxOf(card.view.width, 1)).coerceAtMost(0.65f)
            }
            Mode.DRAG -> {
                card.view.translationX = dx
                card.view.translationY = dy
                card.view.alpha = 0.72f
                updateDropTarget(card)
            }
            Mode.HOLD -> Unit
            else -> return super.dispatchTouchEvent(event)
        }
        return true
    }

    private fun release(event: MotionEvent, card: Card): Boolean {
        val releasedMode = mode
        val droppedOn = target
        val swipeDistance = maxOf(48 * resources.displayMetrics.density, card.view.width * .24f)
        reset()
        when (releasedMode) {
            Mode.HOLD -> actions?.menu(card)
            Mode.DRAG -> if (droppedOn != null) actions?.reorder(card, droppedOn)
            Mode.SWIPE -> if (abs(x - downX) >= swipeDistance) actions?.close(card)
            else -> {
                val handled = super.dispatchTouchEvent(event)
                actions?.idle()
                return handled
            }
        }
        actions?.idle()
        return true
    }

    private fun finishGroupIfReady() {
        val oldSource = source ?: return
        val oldTarget = target ?: return
        if (!canGroup || mode != Mode.DRAG) return
        if (!dwell.hover(oldTarget.key, SystemClock.uptimeMillis())) {
            postDelayed(finishDwell, 16L)
            return
        }
        reset()
        ignoreUntilUp = true
        actions?.group(oldSource, oldTarget)
        actions?.idle()
    }

    private fun updateDropTarget(card: Card) {
        val hovered = if (contains(x, y)) {
            cards.firstOrNull { it !== card && it.view.contains(x, y) }
        } else {
            null
        }
        if (hovered === target) return
        target?.view?.alpha = 1f
        target = hovered
        hovered?.view?.alpha = .83f
        dwell.hover(hovered?.key, SystemClock.uptimeMillis())
        removeCallbacks(finishDwell)
        if (canGroup && hovered != null) postDelayed(finishDwell, TabDragDwell.GROUP_DWELL_MILLIS)
    }

    private fun scrollDrag() {
        val card = source ?: return
        if (mode != Mode.DRAG) return
        getLocationOnScreen(position)
        val bottom = position[1] + height
        val step = (12 * resources.displayMetrics.density).toInt()
        val delta = when {
            y < position[1] + autoScrollMargin -> -step
            y > bottom - autoScrollMargin -> step
            else -> 0
        }
        if (delta != 0) {
            val previousY = scrollY
            scrollBy(0, delta)
            downY -= scrollY - previousY
            card.view.translationY = y - downY
            updateDropTarget(card)
        }
        postDelayed(scrollWhileDragging, 32)
    }

    fun reset() {
        removeCallbacks(longPress)
        removeCallbacks(finishDwell)
        removeCallbacks(scrollWhileDragging)
        source?.view?.apply {
            translationX = 0f
            translationY = 0f
            translationZ = 0f
            alpha = 1f
        }
        target?.view?.alpha = 1f
        source = null
        target = null
        mode = null
        dwell.hover(null, SystemClock.uptimeMillis())
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun cancelChild(rawX: Float, rawY: Float) {
        getLocationOnScreen(position)
        val cancel = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL,
            rawX - position[0], rawY - position[1], 0,
        )
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    private fun View.contains(rawX: Float, rawY: Float): Boolean {
        if (!isShown) return false
        getLocationOnScreen(position)
        val left = position[0]
        val top = position[1]
        return rawX >= left && rawX < left + width && rawY >= top && rawY < top + height
    }
}
