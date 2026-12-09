// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import org.mozilla.geckoview.GeckoView

internal open class GeckoPageFrame(context: Context) : FrameLayout(context) {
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
