// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import android.widget.ScrollView

internal class OmniboxField(context: Context) : EditText(context) {
    var removeCompletion: () -> Boolean = { false }
    var closeOnBack: () -> Boolean = { false }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        (keyCode == KeyEvent.KEYCODE_DEL && removeCompletion()) || super.onKeyDown(keyCode, event)

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && closeOnBack()) return true
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(connection, false) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                (beforeLength > 0 && afterLength == 0 && removeCompletion()) ||
                    super.deleteSurroundingText(beforeLength, afterLength)

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                (beforeLength > 0 && afterLength == 0 && removeCompletion()) ||
                    super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }
    }
}

/**
 * The field stays at the keyboard edge; the other controls and results share a scroll viewport.
 * B43: an optional head (the v12 sheet head and scope chips) sits above both, outside the scroll.
 */
internal class OmniboxSheet(
    context: Context,
    private val field: View,
    private val scroll: View,
    private val head: View? = null,
) : ViewGroup(context) {
    init {
        place(AddressBarPosition.BOTTOM)
    }

    fun place(position: AddressBarPosition) {
        removeAllViews()
        head?.let(::addView)
        if (position == AddressBarPosition.TOP) {
            addView(field)
            addView(scroll)
        } else {
            addView(scroll)
            addView(field)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val availableHeight = MeasureSpec.getSize(heightMeasureSpec)
        val childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val headHeight = head?.takeIf { it.visibility != View.GONE }?.let {
            it.measure(childWidth, MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST))
            it.measuredHeight
        } ?: 0
        field.measure(childWidth, MeasureSpec.makeMeasureSpec((availableHeight - headHeight).coerceAtLeast(0), MeasureSpec.AT_MOST))
        scroll.measure(childWidth, MeasureSpec.makeMeasureSpec((availableHeight - headHeight - field.measuredHeight).coerceAtLeast(0), MeasureSpec.AT_MOST))
        setMeasuredDimension(width, headHeight + field.measuredHeight + scroll.measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var childTop = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val childBottom = childTop + child.measuredHeight
            child.layout(0, childTop, right - left, childBottom)
            childTop = childBottom
        }
    }
}

/** When results grow upward, keep the previously visible items at the same scroll position. */
internal class OmniboxResults(context: Context) : ScrollView(context) {
    var fromBottom = true
    var placeRows: ViewGroup? = null
    private var reset = true
    private var previousViewportHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val rows = placeRows ?: return
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.AT_MOST) return
        val limit = measuredHeight - paddingTop - paddingBottom
        if (rows.measuredHeight <= limit || limit <= 0) return
        val heights = IntArray(rows.childCount) { i ->
            rows.getChildAt(if (fromBottom) rows.childCount - i - 1 else i).measuredHeight
        }
        val clipped = placeListHeight(limit, heights)
        setMeasuredDimension(measuredWidth, clipped + paddingTop + paddingBottom)
    }

    fun resetPosition() {
        reset = true
        scrollTo(0, 0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val oldDistance = if (reset) 0 else (getChildAt(0).height + paddingBottom - previousViewportHeight - scrollY).coerceAtLeast(0)
        super.onLayout(changed, left, top, right, bottom)
        if (fromBottom) scrollTo(0, (getChildAt(0).height + paddingBottom - height - oldDistance).coerceAtLeast(0))
        previousViewportHeight = height
        reset = false
    }
}

/** Keep the best result whole when possible. Half of the farthest row hints that more are available. */
internal fun placeListHeight(available: Int, heights: IntArray): Int {
    var full = 0
    var half = 0
    for (height in heights) {
        if (full > 0 && full + height / 2 <= available) half = full + height / 2
        full += height
        if (full > available) return if (half > 0) half else available
    }
    return full
}

// B46C: unlike a horizontal strip, the v12 action chips fit whole on every line.
// Measure with the actual sheet width (not the display width), including in the tablet dialog.
internal class OmniboxActionFlow(context: Context, private val gap: Int) : ViewGroup(context) {
    private data class Placement(val view: View, val start: Int, val top: Int)
    private val placements = mutableListOf<Placement>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = (width - paddingStart - paddingEnd).coerceAtLeast(0)
        placements.clear()
        var used = 0
        var top = paddingTop
        var lineHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            child.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val next = if (used == 0) 0 else used + gap
            if (used > 0 && next + child.measuredWidth > available) {
                top += lineHeight
                used = 0
                lineHeight = 0
            }
            val start = if (used == 0) 0 else used + gap
            placements.add(Placement(child, start, top))
            used = start + child.measuredWidth
            lineHeight = maxOf(lineHeight, child.measuredHeight)
        }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
            resolveSize(top + lineHeight + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        for ((child, start, y) in placements) {
            val x = if (rtl) width - paddingStart - start - child.measuredWidth else paddingStart + start
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }
}
