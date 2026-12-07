// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import org.mozilla.geckoview.GeckoView

/** Mount the owner's selected Gecko session here before attaching Watch. */
class WatchGeckoView(context: Context) : GeckoView(context) {
    private var watch: WatchSession? = null

    internal fun bindWatch(session: WatchSession) {
        check(watch == null) { "This GeckoView already has a Watch session" }
        watch = session
    }

    internal fun unbindWatch(session: WatchSession) {
        if (watch === session) watch = null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            watch?.pauseFromView()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL || event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            watch?.pauseFromView()
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) watch?.pauseFromView()
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) watch?.pauseFromView()
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) watch?.pauseFromView()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        watch?.pauseFromView()
        super.onDetachedFromWindow()
    }
}
