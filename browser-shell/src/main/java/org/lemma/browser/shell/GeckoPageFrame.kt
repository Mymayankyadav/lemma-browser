// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import org.mozilla.geckoview.GeckoView

internal open class GeckoPageFrame(context: Context) : FrameLayout(context) {
    var gestures: (() -> LinePageGestures.Target?)? = null
    private var touch: FrameTouch? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val target = gestures?.invoke()
            if (target == null && touch == null) return super.dispatchTouchEvent(event)
            val dispatcher = touch ?: FrameTouch(this) { super.dispatchTouchEvent(it) }.also { touch = it }
            dispatcher.start(event, target)
        }
        return touch?.dispatch(event) ?: super.dispatchTouchEvent(event)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        touch?.draw(canvas)
    }

    override fun onDetachedFromWindow() {
        touch?.reset()
        super.onDetachedFromWindow()
    }

    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        // Gecko 145 reports document reorders from the virtual WebView root without a change type.
        // Android needs SUBTREE to discard descendants cached under that root.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.contentChangeTypes == AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED &&
            event.className == "android.webkit.WebView" && child is GeckoView &&
            child.session?.accessibility?.view === child) {
            event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        }
        return super.onRequestSendAccessibilityEvent(child, event)
    }
}
