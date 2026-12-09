// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window

/** Observe owner input before forwarding it to a plain Companion GeckoView or its subframes. */
internal class LiveWatchInput(
    private val window: Window,
    private val view: View,
    private val delegate: Window.Callback,
    pause: () -> Unit,
    private val companionPanel: View? = null,
    private val companionMenuOpen: () -> Boolean = { false },
) : Window.Callback by delegate, AutoCloseable {
    private var pauseIfLive: (() -> Unit)? = pause

    fun isCurrent(): Boolean = pauseIfLive != null && window.callback === this

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if ((event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) &&
            overPage(event)) pauseIfLive?.invoke()
        return delegate.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if ((event.actionMasked == MotionEvent.ACTION_SCROLL || event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) &&
            overPage(event)) pauseIfLive?.invoke()
        return delegate.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && view.hasFocus()) pauseIfLive?.invoke()
        return delegate.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        // A focused Companion menu is still the Owner's sheet. Native dispatch checks window
        // focus independently, so Hide can return to the result snapshot just shared on Send.
        if (!hasFocus && !companionMenuOpen()) pauseIfLive?.invoke()
        delegate.onWindowFocusChanged(hasFocus)
    }

    private fun overPage(event: MotionEvent): Boolean {
        return contains(view, event) && (companionPanel == null || !contains(companionPanel, event))
    }

    private fun contains(surface: View, event: MotionEvent): Boolean {
        if (!surface.isShown) return false
        val location = IntArray(2).also(surface::getLocationInWindow)
        return event.x >= location[0] && event.x < location[0] + surface.width &&
            event.y >= location[1] && event.y < location[1] + surface.height
    }

    override fun close() {
        pauseIfLive = null
        if (window.callback === this) window.callback = delegate
    }
}
