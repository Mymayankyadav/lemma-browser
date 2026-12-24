// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.annotation.TargetApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.lemma.browser.shell.PrivateWindowActivity

/** B60: the Private window's half of the pair. It owns the lease, and so decides when the lock is due. */
@TargetApi(Build.VERSION_CODES.Q)
internal class PrivateWindow(
    private val activity: PrivateWindowActivity,
    private val host: Host,
) : LinkedWindow, AutoCloseable {
    /** UI thread only. */
    interface Host {
        val unlocked: Boolean
        fun lock()
        /** False while the tabs cannot be shown yet; the request then waits for the unlock. */
        fun showNow(request: ShowRequest): Boolean
        fun closeTab(tab: SharedTabKey)
        fun sharedTabs(titles: Boolean): SharedTabs
    }

    private val main = Handler(Looper.getMainLooper())
    private val lease = WindowLease()
    private val expiry = Runnable { if (lease.expire(now())) host.lock() }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // In front, this window's own pause does the same.
            if (intent.action == Intent.ACTION_SCREEN_OFF && lease.place != WindowLease.Place.PRIVATE && lease.end()) host.lock()
        }
    }
    private var pending: ShowRequest? = null
    private var pendingUntil = 0L
    private var switching = false
    private var covered = false
    private var closed = false
    val pair = WindowPair(activity, privateMode = true, own = this)

    init {
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED)
        } else activity.registerReceiver(screenOff, filter)
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** Lemma itself asked for this window. */
    fun launched() {
        covered = false
    }

    /** Android showed this window because the one above it went away, not because anyone asked for Private. */
    fun uncovered(): Boolean = covered && lease.place != WindowLease.Place.TO_PERSONAL

    /** True while the tabs that were open may stay open. */
    fun inFront(): Boolean {
        switching = false
        main.removeCallbacks(expiry)
        return lease.privateInFront(now())
    }

    /** True while a switch by Lemma explains why this window is no longer in front. */
    fun left(): Boolean = lease.privateLeft(now())

    fun stopped() {
        if (switching) covered = true
        switching = false
    }

    /** The owner left Lemma, whatever a switch may have promised. */
    fun end() { lease.end() }

    /** Brings the Personal window forward. [open] is the one-use native hand-off. */
    fun startPersonal(open: () -> Boolean): Boolean {
        if (closed) return false
        if (host.unlocked && lease.startPersonal(now())) startExpiry()
        pair.startSwitch()
        val opened = open()
        if (opened) {
            switching = true
            OneWindow.withoutMotion(activity)
        } else {
            lease.switchFailed()
            pair.switchFailed()
        }
        return opened
    }

    private fun startExpiry() {
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, WindowLease.LIMIT_MILLIS)
    }

    override fun otherWindow(event: WindowEvent) {
        when (event) {
            WindowEvent.LOCK_NOW -> main.postAtFrontOfQueue {
                if (!closed) {
                    lease.end()
                    host.lock()
                }
            }
            WindowEvent.IN_FRONT -> lease.personalInFront(now())
            WindowEvent.SWITCHING -> if (lease.startPrivate(now())) startExpiry()
            WindowEvent.SWITCH_FAILED -> lease.switchFailed()
            // Ahead of anything already queued: a page must not outlive the lease by one drawn frame.
            WindowEvent.LEFT -> if (lease.personalLeft()) main.postAtFrontOfQueue { if (!closed) host.lock() }
        }
    }

    override fun show(request: ShowRequest) {
        if (closed) return
        pending = null
        if (host.showNow(request)) return
        pending = request
        pendingUntil = now() + PENDING_MILLIS
    }

    override fun close(tab: SharedTabKey) { if (!closed) host.closeTab(tab) }

    override fun sharedTabs(titles: Boolean): SharedTabs =
        if (closed) SharedTabs(locked = true, emptyList(), emptyList()) else host.sharedTabs(titles && host.unlocked)

    /** What the owner chose in the Personal window, once this window may show it. */
    fun takeRequest(): ShowRequest? = pending.takeIf { now() < pendingUntil }.also { pending = null }

    override fun close() {
        if (closed) return
        closed = true
        lease.end()
        pending = null
        main.removeCallbacks(expiry)
        runCatching { activity.unregisterReceiver(screenOff) }
        pair.close()
    }

    private companion object {
        const val PENDING_MILLIS = 120_000L
    }
}
