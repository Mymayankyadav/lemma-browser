// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.annotation.TargetApi
import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import java.util.WeakHashMap
import org.lemma.browser.core.ActivityShieldedWindow
import org.lemma.browser.core.NameShield
import org.lemma.browser.core.PrivateNames

/**
 * B60: one browser window and its link to the other one. It watches this window's place on the screen by itself, so a
 * host cannot forget to report that the user left. UI thread only.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class WindowPair(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val own: LinkedWindow,
) : AutoCloseable, WindowLinkClient.Listener, Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private val client = activity.applicationInfo.processName.let { application ->
        if (privateMode) WindowLinkClient(activity, PersonalWindowLinkService::class.java, application, this)
        else WindowLinkClient(activity, PrivateWindowLinkService::class.java, "$application:lemma_private", this)
    }
    val others = OtherTabs(privateMode, if (privateMode) null else NameShield(ActivityShieldedWindow(activity))) {
        client.titles(it)
    }
    /** Runs once this window is off the screen after a switch to the other one. */
    var onceHidden: (() -> Unit)? = null
    private var resumed = false
    private var topResumed = true
    private var switching = false
    private var reported = false
    private var closed = false
    private val switchLimit = Runnable { if (switching && resumed) switchFailed() }
    private val publish = Runnable { WindowLinkHub.changed() }
    private val focusCheck = Runnable { if (!ownsFocus()) report(false) }
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        main.removeCallbacks(focusCheck)
        // Beside another app only focus tells which one is in use. A menu of this window has focus of its own.
        if (focused) report(true) else if (activity.isInMultiWindowMode) main.postDelayed(focusCheck, FOCUS_MILLIS)
    }

    init {
        pairs[activity] = this
        WindowLinkHub.attach(own)
        activity.registerActivityLifecycleCallbacks(this)
        activity.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(focus)
    }

    /** True unless the other window is known not to exist. */
    val otherMayBeOpen: Boolean get() = !closed && client.mayBeOpen

    /** This window's tabs changed. Several changes of one page load go out together. */
    fun ownTabsChanged() {
        main.removeCallbacks(publish)
        if (!closed) main.postDelayed(publish, PUBLISH_MILLIS)
    }

    /** This window locked: the other one hears it now, with no title in the message. */
    fun ownLocked() {
        main.removeCallbacks(publish)
        if (!closed) publish.run()
    }

    fun closeOther(tab: SharedTabKey): Boolean = !closed && client.close(tab)

    fun lockPrivateNow() {
        if (closed || privateMode || others.locked || others.tabs.isEmpty()) return
        // Stop holding titles here before the other process handles the lock request.
        others.listShown(false)
        client.send(WindowEvent.LOCK_NOW)
    }

    /** Lemma is about to bring the other window forward. Call before startActivity. */
    fun startSwitch() {
        if (closed || !resumed || switching) return
        switching = true
        main.postDelayed(switchLimit, WindowLease.LIMIT_MILLIS)
        if (reported) client.send(WindowEvent.SWITCHING)
    }

    /** Android refused it, or the other window never came. This one is still in front. */
    fun switchFailed() {
        if (!switching) return
        endSwitch()
        onceHidden = null
        if (reported) client.send(WindowEvent.SWITCH_FAILED)
        others.place(reported, switching = false)
    }

    private fun endSwitch() {
        switching = false
        main.removeCallbacks(switchLimit)
    }

    /** Asks the hidden window to prepare a tab or its list, before it is brought forward. */
    fun show(request: ShowRequest): Boolean = !closed && client.send(request)

    /** Android's own word for "the window the user is touching". A host forwards it from its activity. */
    fun setTopResumed(top: Boolean) {
        topResumed = top
        report(top)
    }

    private fun report(front: Boolean) {
        val now = front && resumed && topResumed && !closed
        if (reported == now) return
        reported = now
        if (now) client.send(WindowEvent.IN_FRONT) else if (!switching) client.send(WindowEvent.LEFT)
        others.place(now, switching)
    }

    override fun linked() {
        if (reported) client.send(WindowEvent.IN_FRONT)
        others.linked()
    }

    override fun unlinked() {
        privateLocked(false)
        others.gone()
    }

    override fun received(tabs: SharedTabs) {
        if (closed) return
        privateLocked(tabs.locked)
        others.received(tabs)
    }

    /** For Drive's names in this process. While nothing links the windows, a Private one may lock unheard. */
    private fun privateLocked(locked: Boolean) {
        if (!privateMode) PrivateNames.report(locked)
    }

    private fun ownsFocus(): Boolean = WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() }

    override fun onActivityResumed(resumedActivity: Activity) {
        resumed = true
        endSwitch()
        onceHidden = null
        if (!OneWindow.on(activity)) unlinked() else {
            if (!client.mayBeOpen) privateLocked(true)
            client.start()
        }
        report(true)
    }

    override fun onActivityPaused(pausedActivity: Activity) {
        report(false)
        resumed = false
    }

    override fun onActivityStopped(stoppedActivity: Activity) {
        val switched = switching
        endSwitch()
        others.hidden(switched)
        if (client.mayBeOpen) privateLocked(true)
        client.stop()
        onceHidden?.takeIf { switched }?.invoke()
        onceHidden = null
    }

    override fun onActivityDestroyed(destroyedActivity: Activity) = close()
    override fun onActivityCreated(createdActivity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(startedActivity: Activity) = Unit
    override fun onActivitySaveInstanceState(savedActivity: Activity, state: Bundle) = Unit

    override fun close() {
        if (closed) return
        report(false)
        closed = true
        endSwitch()
        onceHidden = null
        others.hidden(switched = false)
        others.gone()
        others.viewer = null
        main.removeCallbacks(focusCheck)
        main.removeCallbacks(publish)
        client.stop()
        WindowLinkHub.detach(own)
        activity.unregisterActivityLifecycleCallbacks(this)
        activity.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
        pairs.remove(activity, this)
    }

    companion object {
        private const val FOCUS_MILLIS = 250L
        private const val PUBLISH_MILLIS = 100L
        private val pairs = WeakHashMap<Activity, WindowPair>()

        fun of(activity: Activity): WindowPair? = pairs[activity]
    }
}
