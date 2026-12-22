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

/**
 * B60: one browser window and its link to the other one. It watches this window's place on the screen by itself, so a
 * host cannot forget to report that the user left. UI thread only.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class WindowPair(
    private val activity: Activity,
    privateMode: Boolean,
    private val own: LinkedWindow,
) : AutoCloseable, WindowLinkClient.Listener, Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private val client = activity.applicationInfo.processName.let { application ->
        if (privateMode) WindowLinkClient(activity, PersonalWindowLinkService::class.java, application, this)
        else WindowLinkClient(activity, PrivateWindowLinkService::class.java, "$application:lemma_private", this)
    }
    private var resumed = false
    private var topResumed = true
    private var switching = false
    private var reported = false
    private var closed = false
    private val switchLimit = Runnable { if (switching && resumed) switchFailed() }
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
        if (reported) client.send(WindowEvent.SWITCH_FAILED)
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
    }

    private fun ownsFocus(): Boolean = WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() }

    override fun linked() {
        if (reported) client.send(WindowEvent.IN_FRONT)
    }

    override fun unlinked() = Unit

    override fun onActivityResumed(resumedActivity: Activity) {
        resumed = true
        endSwitch()
        client.start()
        report(true)
    }

    override fun onActivityPaused(pausedActivity: Activity) {
        report(false)
        resumed = false
    }

    override fun onActivityStopped(stoppedActivity: Activity) {
        endSwitch()
        client.stop()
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
        main.removeCallbacks(focusCheck)
        client.stop()
        WindowLinkHub.detach(own)
        activity.unregisterActivityLifecycleCallbacks(this)
        activity.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
        pairs.remove(activity, this)
    }

    companion object {
        private const val FOCUS_MILLIS = 250L
        private val pairs = WeakHashMap<Activity, WindowPair>()

        fun of(activity: Activity): WindowPair? = pairs[activity]
    }
}
