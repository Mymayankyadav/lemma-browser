// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.ActivityManager
import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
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
) {
    companion object {
        private const val TAG = "LemmaB1"
        private const val WINDOW_MS = 2500L

        @JvmStatic
        fun run(activity: MainActivity, instrumentation: Instrumentation) {
            val html = instrumentation.context.assets.open("b1.html").use { it.readBytes() }
            B1LoopbackPage(html).use { page ->
                B1LifecycleFixture(activity, instrumentation, page).exercise(page.url)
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

    private data class PageState(val ms: Long, val ticks: Int, val frames: Int, val visibility: String,
        val visibilityChanges: Int, val expired: Boolean) {
        fun json() = JSONObject().put("ms", ms).put("ticks", ticks).put("frames", frames)
            .put("visibility", visibility).put("visibilityChanges", visibilityChanges).put("expired", expired)
    }

    private data class Snapshot(val elapsedMs: Long, val page: PageState?, val reports: Int, val native: JSONObject) {
        fun json() = JSONObject().put("elapsedMs", elapsedMs).put("page", page?.json() ?: JSONObject.NULL)
            .put("reports", reports).put("native", native)
    }

    private fun exercise(url: String) {
        check(await(90_000) {
            activity.title.toString() == "Lemma browser fixture" && activity.hasWindowFocus()
        }) { "The sample did not reach its foreground catalogue" }

        val timeout = Runnable { stop("deadline") }
        val stopButton = onUi {
            view = checkNotNull(findGeckoView(activity.window.decorView))
            session = checkNotNull(view.session)
            val button = Button(activity).apply {
                text = "Stop B1 fixture"
                setOnClickListener { stop("button") }
            }
            val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            params.bottomMargin = (48 * activity.resources.displayMetrics.density).toInt()
            activity.addContentView(button, params)
            button.postDelayed(timeout, 30_000)
            button
        }
        val original = onUi {
            val previous = session.contentDelegate to session.navigationDelegate
            session.contentDelegate = observationDelegate()
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> =
                    GeckoResult.fromValue(if (request.uri == url) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }
            session.loadUri(url)
            previous
        }
        var background = "not-attempted"
        try {
            check(await(12_000) { stopped || (pageState?.visibility == "visible" && contentPaints > 0) }) {
                "The passive loopback page did not report visible state and first content paint"
            }
            if (onUi { stopped }) return
            val (foregroundStart, foregroundEnd) = measure("foreground-attached")
            if (onUi { stopped }) return
            check(checkNotNull(foregroundEnd.page).ticks > checkNotNull(foregroundStart.page).ticks &&
                foregroundEnd.page.frames > foregroundStart.page.frames) { "Foreground control made no script or frame progress" }

            onUi { check(view.releaseSession() === session && view.session == null && session.isOpen) }
            val (_, detachedEnd) = measure("foreground-session-detached")
            if (onUi { stopped }) return
            onUi { view.setSession(session) }
            val reattached = await(5000) { !stopped && pageState?.visibility == "visible" && reports > detachedEnd.reports }
            record(if (reattached) "reattached-report-observed" else "reattached-no-report-observed", snapshot())

            background = if (reattached) observeBackground() else "skipped-no-reattach-report"
            onUi {
                if (!stopped && activity.hasWindowFocus()) {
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
            publish(background, cleanup)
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
            attemptB1TaskMove(stopped || activity.isFinishing || activity.isDestroyed, interactive(), locked()) {
                activity.moveTaskToBack(true)
            }
        }
        if (toBack != B1TaskMove.MOVED) return "move-to-back-${toBack.evidence}"
        if (!await(5000) { !activity.hasWindowFocus() && activity.lifecycle.currentState.name != "RESUMED" }) {
            return "background-not-observed"
        }
        val (_, end) = measure("background-owned-task")
        val toFront = onUi {
            attemptB1TaskReturn(stopped || activity.isFinishing || activity.isDestroyed, interactive(), locked()) {
                task.moveToFront()
            }
        }
        if (toFront != B1TaskMove.MOVED) return "move-to-front-${toFront.evidence}"
        if (!await(5000) { activity.hasWindowFocus() }) return "return-not-observed"
        val resumedReports = await(2500) { pageState?.visibility == "visible" && reports > end.reports }
        record(if (resumedReports) "returned-report-observed" else "returned-no-report-observed", snapshot())
        return if (resumedReports) "observed-and-returned" else "returned-without-page-report"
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
        Snapshot(SystemClock.elapsedRealtime() - initialTime, pageState, reports,
            JSONObject().put("lifecycle", activity.lifecycle.currentState.name)
                .put("focus", activity.hasWindowFocus()).put("windowVisible", view.windowVisibility == View.VISIBLE)
                .put("viewAttached", view.isAttachedToWindow).put("sessionAttached", view.session === session)
                .put("sessionOpen", session.isOpen).put("interactive", interactive()).put("locked", locked())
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

    private fun publish(background: String, cleanup: Boolean) {
        val result = JSONObject().put("sdk", Build.VERSION.SDK_INT).put("release", Build.VERSION.RELEASE)
            .put("model", Build.MODEL).put("abi", Build.SUPPORTED_ABIS.first())
            .put("gecko", "145.0.20251124145406").put("background", background)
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

    private fun <T> onUi(action: () -> T): T {
        val task = FutureTask(action)
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}
