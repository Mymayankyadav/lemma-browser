// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.ActivityManager
import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.NotificationManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.FutureTask

internal class B1LifecycleFixture private constructor(
    private val activity: MainActivity,
    private val instrumentation: Instrumentation,
    private val loopback: B1LoopbackPage,
    private val observeLockedScreen: Boolean,
) {
    companion object {
        private const val TAG = "LemmaB1"
        private const val WINDOW_MS = 2500L
        private const val LOCK_WAIT_MS = 30_000L
        private const val LOCK_WINDOW_MS = 60_000L
        private const val LOCK_POLL_MS = 1000L

        fun isScreenOffAndLocked(displayState: Int, locked: Boolean) = displayState == Display.STATE_OFF && locked

        @JvmStatic
        @JvmOverloads
        fun run(activity: MainActivity, instrumentation: Instrumentation, observeLockedScreen: Boolean = false) {
            val html = instrumentation.context.assets.open("b1.html").use { it.readBytes() }
            B1LoopbackPage(html).use { page ->
                B1LifecycleFixture(activity, instrumentation, page, observeLockedScreen).exercise(page.url)
            }
        }
    }

    private val windows = JSONArray()
    private val initialTime = SystemClock.elapsedRealtime()
    private lateinit var view: GeckoView
    private lateinit var session: GeckoSession
    private var pageState: PageState? = null
    private var reports = 0
    private var contentPaints = 0
    private var paintResets = 0
    private var stopSource: String? = null
    private val stopped get() = stopSource != null
    private val active get() = !stopped && !activity.isFinishing && !activity.isDestroyed

    private data class PageState(val ms: Long, val ticks: Int, val frames: Int, val visibility: String,
        val visibilityChanges: Int, val expired: Boolean) {
        fun json() = JSONObject().put("ms", ms).put("ticks", ticks).put("frames", frames)
            .put("visibility", visibility).put("visibilityChanges", visibilityChanges).put("expired", expired)
    }

    private data class Snapshot(
        val elapsedMs: Long,
        val page: PageState?,
        val reports: Int,
        val active: Boolean,
        val interactive: Boolean,
        val locked: Boolean,
        val displayState: Int,
        val native: JSONObject,
    ) {
        val screenOffAndLocked get() = isScreenOffAndLocked(displayState, locked)

        fun json() = JSONObject().put("elapsedMs", elapsedMs).put("page", page?.json() ?: JSONObject.NULL)
            .put("reports", reports).put("native", native.put("interactive", interactive).put("locked", locked)
                .put("displayState", displayState))
    }

    private fun exercise(url: String) {
        check(await(90_000) {
            activity.title.toString() == "Lemma browser fixture" && activity.hasWindowFocus()
        }) { "The sample did not reach its foreground catalogue" }

        val timeout = Runnable { stop("deadline") }
        val (stopButton, original) = onUi {
            if (!active) return@onUi null
            view = checkNotNull(findGeckoView(activity.window.decorView))
            session = checkNotNull(view.session)
            val previous = session.contentDelegate to session.navigationDelegate
            session.contentDelegate = observationDelegate()
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> =
                    GeckoResult.fromValue(if (request.uri == url) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }
            session.loadUri(url)
            val button = Button(activity).apply {
                text = "Stop B1 fixture"
                setOnClickListener { stop("button") }
            }
            val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            params.bottomMargin = (48 * activity.resources.displayMetrics.density).toInt()
            activity.addContentView(button, params)
            button.postDelayed(timeout, if (observeLockedScreen) 120_000 else 30_000)
            button to previous
        } ?: return
        var background = "not-attempted"
        var ownerLock = "not-attempted"
        try {
            check(await(12_000) { stopped || (pageState?.visibility == "visible" && contentPaints > 0) }) {
                "The passive loopback page did not report visible state and first content paint"
            }
            if (onUi { stopped }) return
            val (foregroundStart, foregroundEnd) = measure("foreground-attached")
            if (onUi { stopped }) return
            check(checkNotNull(foregroundEnd.page).ticks > checkNotNull(foregroundStart.page).ticks &&
                foregroundEnd.page.frames > foregroundStart.page.frames) { "Foreground control made no script or frame progress" }

            if (!changeAttachmentIfActive { check(view.releaseSession() === session && view.session == null && session.isOpen) }) return
            val (_, detachedEnd) = measure("foreground-session-detached")
            if (!changeAttachmentIfActive { view.setSession(session) }) return
            val reattached = await(5000) { !stopped && pageState?.visibility == "visible" && reports > detachedEnd.reports }
            record(if (reattached) "reattached-report-observed" else "reattached-no-report-observed", snapshot())

            if (observeLockedScreen) {
                ownerLock = if (reattached) observeOwnerLock() else "skipped-no-reattach-report"
            } else {
                background = if (reattached) observeBackground() else "skipped-no-reattach-report"
            }
            onUi {
                if (active && activity.hasWindowFocus()) {
                    check(stopButton.isShown && stopButton.performClick() && stopped) { "Visible Stop control did not finish the fixture" }
                }
            }
        } finally {
            onUi {
                stopButton.removeCallbacks(timeout)
                if (session.isOpen) {
                    session.contentDelegate = original.first
                    session.navigationDelegate = original.second
                }
                if (!activity.isFinishing) activity.finish()
            }
            val cleanup = await(5000) { activity.isDestroyed && !session.isOpen }
            loopback.close()
            publish(background, ownerLock, cleanup)
            check(cleanup) { "The B1 fixture activity or Gecko session did not close" }
        }
    }

    private fun observationDelegate() = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            if (title == null || !title.startsWith("B1|")) return
            val fields = title.split('|')
            check(fields.size == 7)
            pageState = PageState(fields[1].toLong(), fields[2].toInt(), fields[3].toInt(),
                fields[4], fields[5].toInt(), fields[6].toBooleanStrict())
            reports++
        }

        override fun onFirstContentfulPaint(session: GeckoSession) { contentPaints++ }
        override fun onPaintStatusReset(session: GeckoSession) { paintResets++ }
    }

    private fun observeBackground(): String {
        val task = onUi {
            val taskId = activity.taskId
            val tasks = activity.getSystemService(ActivityManager::class.java)?.appTasks
            findOwnedB1Task(tasks, taskId) { candidate ->
                val info: ActivityManager.RecentTaskInfo? = candidate.taskInfo
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= 29) info?.taskId else info?.id
            }
        } ?: return "owned-task-unavailable"
        val toBack = onUi {
            attemptB1TaskMove(!active, interactive(), locked()) {
                activity.moveTaskToBack(true)
            }
        }
        if (toBack != B1TaskMove.MOVED) return "move-to-back-${toBack.evidence}"
        if (!await(5000) { !activity.hasWindowFocus() && activity.lifecycle.currentState.name != "RESUMED" }) {
            return "background-not-observed"
        }
        val (_, end) = measure("background-owned-task")
        val toFront = onUi {
            attemptB1TaskReturn(!active, interactive(), locked()) {
                task.moveToFront()
            }
        }
        if (toFront != B1TaskMove.MOVED) return "move-to-front-${toFront.evidence}"
        if (!await(5000) { activity.hasWindowFocus() }) return "return-not-observed"
        val resumedReports = await(2500) { pageState?.visibility == "visible" && reports > end.reports }
        record(if (resumedReports) "returned-report-observed" else "returned-no-report-observed", snapshot())
        return if (resumedReports) "observed-and-returned" else "returned-without-page-report"
    }

    private fun observeOwnerLock(): String {
        Log.i(TAG, "owner-lock-wait: lock within ${LOCK_WAIT_MS / 1000}s, keep locked for ${LOCK_WINDOW_MS / 1000}s")
        val waitStarted = SystemClock.elapsedRealtime() - initialTime
        var start = snapshot()
        while (start.active && !start.screenOffAndLocked && start.elapsedMs - waitStarted < LOCK_WAIT_MS) {
            SystemClock.sleep(LOCK_POLL_MS)
            start = snapshot()
        }
        if (!start.active || !start.screenOffAndLocked) {
            record("owner-lock-not-observed", start)
            return if (start.active) "not-observed" else "stopped"
        }

        var terminal = start
        var lastLocked = start
        var lockedSamples = 1
        var lastNewReportMs: Long? = null
        while (terminal.active && terminal.screenOffAndLocked && terminal.elapsedMs - start.elapsedMs < LOCK_WINDOW_MS) {
            SystemClock.sleep(LOCK_POLL_MS)
            terminal = snapshot()
            if (terminal.active && terminal.screenOffAndLocked) {
                if (terminal.reports > lastLocked.reports) lastNewReportMs = terminal.elapsedMs - start.elapsedMs
                lastLocked = terminal
                lockedSamples++
            }
        }
        windows.put(JSONObject().put("phase", "owner-locked-screen").put("start", start.json())
            .put("end", lastLocked.json()).put("terminal", terminal.json()).put("lockedSamples", lockedSamples)
            .put("firstToLastLockedSampleMs", lastLocked.elapsedMs - start.elapsedMs)
            .put("lastNewReportMs", lastNewReportMs ?: JSONObject.NULL))
        return when {
            !terminal.active -> "stopped"
            terminal.screenOffAndLocked -> "window-elapsed"
            else -> "screen-on-or-unlocked"
        }
    }

    private fun measure(phase: String): Pair<Snapshot, Snapshot> {
        val start = snapshot()
        await(WINDOW_MS) { stopped }
        val end = snapshot()
        windows.put(JSONObject().put("phase", phase).put("start", start.json()).put("end", end.json()))
        return start to end
    }

    private fun record(phase: String, state: Snapshot) {
        windows.put(JSONObject().put("phase", phase).put("state", state.json()))
    }

    private fun snapshot(): Snapshot = onUi {
        val displayState = activity.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
        Snapshot(SystemClock.elapsedRealtime() - initialTime, pageState, reports, active, interactive(), locked(),
            displayState,
            JSONObject().put("lifecycle", activity.lifecycle.currentState.name)
                .put("focus", activity.hasWindowFocus()).put("windowVisible", view.windowVisibility == View.VISIBLE)
                .put("viewAttached", view.isAttachedToWindow).put("sessionAttached", view.session === session)
                .put("sessionOpen", session.isOpen)
                .put("notificationsEnabled", activity.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
                .put("contentPaints", contentPaints).put("paintResets", paintResets))
    }

    private fun interactive() = activity.getSystemService(PowerManager::class.java).isInteractive
    private fun locked() = activity.getSystemService(KeyguardManager::class.java).isDeviceLocked

    private fun stop(source: String) {
        if (stopped) return
        stopSource = source
        Log.i(TAG, "stop=$source elapsedMs=${SystemClock.elapsedRealtime() - initialTime}")
        try {
            loopback.stop()
        } finally {
            activity.finish()
        }
    }

    private fun publish(background: String, ownerLock: String, cleanup: Boolean) {
        val result = JSONObject().put("sdk", Build.VERSION.SDK_INT).put("release", Build.VERSION.RELEASE)
            .put("model", Build.MODEL).put("abi", Build.SUPPORTED_ABIS.first())
            .put("gecko", "145.0.20251124145406").put("background", background).put("ownerLock", ownerLock)
            .put("stopSource", stopSource ?: "cleanup").put("activityAndSessionClosed", cleanup)
            .put("loopbackClosed", true)
        for (index in 0 until windows.length()) Log.i(TAG, windows.getJSONObject(index).toString())
        Log.i(TAG, result.toString())
        instrumentation.addResults(Bundle().apply {
            putString("b1_lifecycle_evidence", result.put("measurements", windows).toString())
        })
    }

    private fun findGeckoView(root: View): GeckoView? {
        if (root is GeckoView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) findGeckoView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun await(timeout: Long, predicate: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (onUi(predicate)) return true
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        return false
    }

    private fun changeAttachmentIfActive(action: () -> Unit): Boolean = onUi {
        if (!active) return@onUi false
        action()
        true
    }

    private fun <T> onUi(action: () -> T): T {
        val task = FutureTask(action)
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}
