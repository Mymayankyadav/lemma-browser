// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * Wrap the visible research surface (including its progress card). Native input
 * pauses before the event reaches a child; window loss and screen lock fail
 * closed. The host also reports its lifecycle and the mini-browser bubble.
 * Regaining visibility never resumes a run without the owner's Resume action.
 */
class ResearchWatchView(context: Context, private val controller: ResearchRunController) : FrameLayout(context) {
    private var mounted = false
    private var foreground = false
    private var bubble = false
    private var receiverRegistered = false
    private var startHandoff: String? = null
    private var startDismissed = false
    private val screenChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshWatchState()
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        refreshWatchState()
    }

    fun setBubble(value: Boolean) {
        bubble = value
        refreshWatchState()
    }

    /** A positive setup submission, consumed once after that dialog has been dismissed. */
    fun armStartHandoff(runId: String) {
        startHandoff = runId
        startDismissed = false
    }

    fun completeStartHandoff() {
        startDismissed = true
        refreshWatchState()
    }

    fun cancelStartHandoff() {
        startHandoff = null
        startDismissed = false
    }

    fun refreshWatchState() {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val locked = keyguard?.isKeyguardLocked != false || power?.isInteractive != true
        val state = ResearchWatchState(
            isWatching = mounted && isShown && hasWindowFocus(),
            isForeground = foreground && mounted,
            isLocked = locked,
            isBubble = bubble,
        )
        controller.ownerWatchChanged(state)
        if (!mounted || !isShown || !foreground || locked || bubble) cancelStartHandoff()
        val submitted = startHandoff
        if (submitted != null && startDismissed && state.isWatching) {
            cancelStartHandoff()
            val progress = controller.progress()
            if (progress?.runId == submitted && progress.state == ResearchState.PAUSED &&
                progress.pauseReason == ResearchPauseReason.NOT_WATCHING
            ) controller.resume()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelStartHandoff()
            controller.ownerTouched()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mounted = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(screenChanges, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(screenChanges, filter)
        }
        receiverRegistered = true
        refreshWatchState()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        refreshWatchState()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // Android can call this from View's constructor before our fields exist.
        if (mounted) refreshWatchState()
    }

    override fun onDetachedFromWindow() {
        mounted = false
        refreshWatchState()
        if (receiverRegistered) {
            context.unregisterReceiver(screenChanges)
            receiverRegistered = false
        }
        super.onDetachedFromWindow()
    }
}
