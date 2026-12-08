// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.Context
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** A native content page that leaves the surrounding browser toolbar in its own layout. */
internal class BrowserContentOverlay(
    context: Context,
    private val onBack: () -> Unit,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {
    private val accessibility = mutableMapOf<View, Int>()
    private var releaseBack: (() -> Unit)? = null
    var isShowing = false
        private set

    init { isFocusableInTouchMode = true }

    fun showIn(viewport: FrameLayout) {
        check(!isShowing && parent == null)
        for (index in 0 until viewport.childCount) {
            val page = viewport.getChildAt(index)
            accessibility[page] = page.importantForAccessibility
            page.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        isShowing = true
        viewport.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        requestFocus()
    }

    fun dismiss() {
        if (!isShowing) return
        isShowing = false
        releaseBack?.invoke()
        releaseBack = null
        accessibility.forEach { (page, previous) -> page.importantForAccessibility = previous }
        accessibility.clear()
        onDismiss()
        (parent as? FrameLayout)?.removeView(this)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = findOnBackInvokedDispatcher()
            val callback = OnBackInvokedCallback { onBack() }
            dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            releaseBack = { dispatcher?.unregisterOnBackInvokedCallback(callback) }
        }
    }

    override fun onDetachedFromWindow() {
        dismiss()
        super.onDetachedFromWindow()
    }
}
