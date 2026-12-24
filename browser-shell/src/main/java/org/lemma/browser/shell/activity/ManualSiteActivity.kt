// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.activity

import android.app.KeyguardManager
import android.os.PowerManager
import android.view.View

/** The view supplies a selected Personal tab only while its browser surface is visible. */
internal class ManualSiteActivity(
    private val view: View,
    val tracker: SiteActivityTracker,
    private val selected: () -> String?,
) : Runnable, AutoCloseable {
    val identity = Any()
    private val power = view.context.getSystemService(PowerManager::class.java)
    private val lock = view.context.getSystemService(KeyguardManager::class.java)

    override fun run() = sample()

    fun sample(visible: Boolean = true) {
        view.removeCallbacks(this)
        if (tracker.retired) return
        val shown = visible && view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE
        val focused = shown && view.hasWindowFocus()
        val unlocked = focused && power?.isInteractive == true &&
            lock?.let { !it.isKeyguardLocked && !it.isDeviceLocked } == true
        tracker.focus(selected(), shown, focused, unlocked)
        if (focused && !tracker.retired) view.postDelayed(this, SiteActivityTracker.HEARTBEAT_MILLIS)
    }

    fun interaction() {
        sample()
        selected()?.let(tracker::interacted)
    }

    fun request(tab: String, navigation: SiteNavigation) {
        sample()
        tracker.request(tab, navigation)
    }

    fun revoke() {
        view.removeCallbacks(this)
        tracker.revoke()
    }

    override fun close() {
        view.removeCallbacks(this)
        tracker.close()
    }
}
