// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.mozilla.geckoview.GeckoView

internal fun renderedBrowserPage(activity: Activity): GeckoView? {
    val shell = browserShell(activity) ?: return null
    return visibleGeckoViews(shell).singleOrNull { it.parent is FrameLayout }
}

internal fun browserContentViewport(activity: Activity): FrameLayout? {
    val shell = browserShell(activity) ?: return null
    // The slow-load indicator shares the viewport's wrapper for both native and Gecko pages.
    val area = shell.findViewById<View>(R.id.browser_slow_load)?.parent as? FrameLayout ?: return null
    return (0 until area.childCount).asSequence()
        .map(area::getChildAt)
        .filterIsInstance<FrameLayout>()
        .singleOrNull { it.isAttachedToWindow && it.isShown }
}

private fun browserShell(activity: Activity): ManualTabView? {
    val address = activity.findViewById<View>(R.id.browser_address) ?: return null
    return generateSequence(address.parent) { it.parent }.filterIsInstance<ManualTabView>().firstOrNull()
}

private fun visibleGeckoViews(view: View): Sequence<GeckoView> {
    if (!view.isAttachedToWindow || !view.isShown) return emptySequence()
    return when (view) {
        is GeckoView -> sequenceOf(view)
        is ViewGroup -> (0 until view.childCount).asSequence().flatMap { visibleGeckoViews(view.getChildAt(it)) }
        else -> emptySequence()
    }
}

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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handleBackKey(event) || super.dispatchKeyEvent(event)

    private fun handleBackKey(event: KeyEvent): Boolean {
        if (!isShowing || event.keyCode != KeyEvent.KEYCODE_BACK) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val restoreWindowCallback = interceptWindowBack()
        releaseBack = restoreWindowCallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val dispatcher = findOnBackInvokedDispatcher() ?: return
            val back = OnBackInvokedCallback { onBack() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
            releaseBack = {
                dispatcher.unregisterOnBackInvokedCallback(back)
                restoreWindowCallback?.invoke()
            }
        }
    }

    private fun interceptWindowBack(): (() -> Unit)? {
        val window = (context as? Activity)?.window ?: return null
        val previous = window.callback ?: return null
        // Legacy Back keys reach the shell ancestor before the focused content page.
        var intercept: ((KeyEvent) -> Boolean)? = { hasFocus() && handleBackKey(it) }
        val callback = object : Window.Callback by previous {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                intercept?.invoke(event) == true || previous.dispatchKeyEvent(event)
        }
        window.callback = callback
        return {
            intercept = null
            if (window.callback === callback) window.callback = previous
        }
    }

    override fun onDetachedFromWindow() {
        dismiss()
        super.onDetachedFromWindow()
    }

    companion object {
        fun dismissFrom(viewport: FrameLayout) {
            (viewport.childCount - 1 downTo 0)
                .mapNotNull { viewport.getChildAt(it) as? BrowserContentOverlay }
                .forEach(BrowserContentOverlay::dismiss)
        }
    }
}
