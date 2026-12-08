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

/** Measure the field and its controls first, leaving the remaining room for scrollable results. */
internal class OmniboxSheet(context: Context, private val controls: View, private val results: View) : ViewGroup(context) {
    private var position = AddressBarPosition.BOTTOM

    init { place(position) }

    fun place(position: AddressBarPosition) {
        this.position = position
        removeAllViews()
        if (position == AddressBarPosition.TOP) {
            addView(controls)
            addView(results)
        } else {
            addView(results)
            addView(controls)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val availableHeight = MeasureSpec.getSize(heightMeasureSpec)
        val childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        controls.measure(childWidth, MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST))
        results.measure(childWidth, MeasureSpec.makeMeasureSpec(availableHeight - controls.measuredHeight, MeasureSpec.AT_MOST))
        setMeasuredDimension(width, controls.measuredHeight + results.measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var childTop = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val childBottom = childTop + child.measuredHeight
            child.layout(0, childTop, right - left, childBottom)
            childTop = childBottom
        }
    }
}

/** When results grow upward, keep the previously visible items at the same scroll position. */
internal class OmniboxResults(context: Context) : ScrollView(context) {
    var fromBottom = true
    private var reset = true
    private var previousViewportHeight = 0

    fun resetPosition() {
        reset = true
        scrollTo(0, 0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val oldDistance = if (reset) 0 else (getChildAt(0).height - previousViewportHeight - scrollY).coerceAtLeast(0)
        super.onLayout(changed, left, top, right, bottom)
        if (fromBottom) scrollTo(0, (getChildAt(0).height - height - oldDistance).coerceAtLeast(0))
        previousViewportHeight = height
        reset = false
    }
}
