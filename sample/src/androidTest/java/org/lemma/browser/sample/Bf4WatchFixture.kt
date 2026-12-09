// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Matrix
import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.ViewStep
import org.lemma.browser.agent.watch.ViewStepExecutor
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchAuditEvent
import org.lemma.browser.agent.watch.WatchAuditPhase
import org.lemma.browser.agent.watch.WatchCommand
import org.lemma.browser.agent.watch.WatchGeckoView
import org.lemma.browser.agent.watch.WatchOperation
import org.lemma.browser.agent.watch.WatchAction
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.WatchRuntimeFixture
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.guard.NetworkDecision
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal object Bf4WatchFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) = run(activity, instrumentation, null)

    @JvmStatic
    fun guardLifecycle(activity: MainActivity, instrumentation: Instrumentation) =
        run(activity, instrumentation, UUID.randomUUID().toString().replace("-", ""))

    @JvmStatic
    fun liveOverlay(activity: MainActivity, instrumentation: Instrumentation) = run(activity, instrumentation, null, live = true)

    private fun run(activity: MainActivity, instrumentation: Instrumentation, token: String?, live: Boolean = false) {
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val networkAudits = CopyOnWriteArrayList<NetworkDecision>()
        val extension = checkNotNull(awaitGecko(instrumentation) { WatchRuntimeFixture.install(runtime) { networkAudits.add(it) } })
        check(!extension.metaData.allowedInPrivateBrowsing)
        val paint = CompletableFuture<String>()
        val titles = CopyOnWriteArrayList<String>()
        val audits = mutableListOf<WatchAuditEvent>()
        var mayRead = true
        var mayView = true
        var holdLiveDispatch = false
        var approvalWaiting = false
        val policy = WatchPolicy { origin, action ->
            origin.value == "https://watch.fixture.invalid" && if (action == WatchAction.READ) mayRead else mayView
        }
        instrumentation.onUi {
            val view = WatchGeckoView(activity)
            check(runCatching { WatchRuntimeFixture.attach(view, extension, { true }, policy) { } }
                .exceptionOrNull() is IllegalArgumentException)
            val privateTab = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).build())
            privateTab.open(runtime)
            view.setSession(privateTab)
            try {
                val failure = runCatching { WatchRuntimeFixture.attach(view, extension, { true }, policy) { } }.exceptionOrNull()
                check(failure is IllegalArgumentException && failure.message == "Private tabs cannot attach to Watch")
            } finally {
                view.releaseSession()
                privateTab.close()
            }
        }
        var closeTab: (() -> Unit)? = null
        var selected: WatchGeckoView? = null
        try {
            val watch = instrumentation.onUi {
                val view = if (live) GeckoView(activity) else WatchGeckoView(activity)
                val session = GeckoSession()
                selected = view as? WatchGeckoView
                session.contentDelegate = object : GeckoSession.ContentDelegate {
                    override fun onTitleChange(session: GeckoSession, title: String?) {
                        if (title != null) titles.add(title)
                        if (title != null && title in paintOutcomes) paint.complete(title)
                    }
                }
                activity.setContentView(view)
                session.open(runtime)
                view.setSession(session)
                val audit = WatchAudit { event ->
                    audits.add(event)
                    if (holdLiveDispatch && event.phase == WatchAuditPhase.ATTEMPT) approvalWaiting = true
                }
                val watch = if (view is WatchGeckoView) WatchRuntimeFixture.attach(view, extension, view::hasWindowFocus, policy, audit)
                else WatchRuntimeFixture.attachLive(view, activity.window, extension, view::hasWindowFocus, policy, audit)
                check(watch.isMountedOn(view))
                closeTab = {
                    watch.close()
                    view.releaseSession()
                    if (session.isOpen) session.close()
                }
                check(view.requestFocus())
                session.setActive(true)
                session.loadUri(WatchRuntimeFixture.PAGE + (token?.let { "?run=$it" } ?: ""))
                watch
            }
            val outcome = try { paint.get(20, TimeUnit.SECONDS) } catch (timeout: TimeoutException) {
                throw IllegalStateException("Watch first-paint fixture stalled; observed titles: $titles", timeout)
            }
            check(outcome == "Watch fixture passed") { outcome }
            if (token != null) {
                await("the initial unguarded fixture request") { arrivals(token, "control") == 1 }
                check(arrivals(token, "lifecycle") == 0)
            }
            check(instrumentation.onUi(watch::resumeFromOwner)) {
                instrumentation.onUi { FixtureTest.driveWindowState(activity) } +
                    ", " + FixtureTest.currentFixtureWindow(instrumentation)
            }

            if (live) {
                fun readAndHide() = instrumentation.onUi(watch::readViewTargets).get(5, TimeUnit.SECONDS).let { snapshot ->
                    val target = snapshot.elements.entries.single { it.value.text == "Fixture heading" }
                    check(target.key.startsWith("pm:watch:") && snapshot.viewport.contains(target.value.bounds))
                    val page = ViewPageGeometry("watch-fixture", snapshot.viewport, snapshot.elements)
                    val executor = ViewStepExecutor({
                        ViewPageState(page, ViewSessionMode.LIVE, "watch-attach",
                            approvalWaiting = approvalWaiting, viewAllowed = true)
                    }, { _, _ -> false }, watch::apply, {})
                    instrumentation.onUi { executor.execute(ViewStep.Overlay(WatchOperation.HIDE, listOf(target.key), null)) }
                        .get(8, TimeUnit.SECONDS)
                }
                instrumentation.onUi { holdLiveDispatch = true }
                check(readAndHide().refusal != null)
                check(instrumentation.onUi {
                    approvalWaiting && audits.none { it.phase == WatchAuditPhase.RESULT && it.operation == WatchOperation.HIDE }
                })
                instrumentation.onUi {
                    holdLiveDispatch = false
                    approvalWaiting = false
                    check(watch.resumeFromOwner())
                }
                check(instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS).items().size == 2)
                check(readAndHide().refusal == null)
                val remaining = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
                check(remaining.items().single().getString("name") == "Fixture link")
                instrumentation.onUi {
                    val root = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                    val browserView = root.getChildAt(0) as GeckoView
                    val location = IntArray(2).also(browserView::getLocationInWindow)
                    val now = SystemClock.uptimeMillis()
                    val input = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                        location[0] + 10f, location[1] + 10f, 0)
                    try {
                        activity.window.callback.dispatchTouchEvent(input)
                        check(watch.read().isCompletedExceptionally) { "Live Watch did not pause before native page input" }
                        input.action = MotionEvent.ACTION_CANCEL
                        activity.window.callback.dispatchTouchEvent(input)
                    } finally {
                        input.recycle()
                    }
                }
                return
            }

            val first = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
            val items = first.items()
            check(first.getBoolean("untrusted") && items.map { it.getString("name") } == listOf("Fixture heading", "Fixture link"))
            check(items[0].has("href") && items[0].isNull("href"))
            check(items[1].getString("href") == "http://127.0.0.1:8765/book.html")
            val heading = items[0].getString("ref")
            val link = items[1].getString("ref")
            instrumentation.onUi {
                mayView = false
                check(watch.apply(WatchCommand(WatchOperation.DIM, first.getString("snapshot"), listOf(heading)))
                    .isCompletedExceptionally)
                mayRead = false
                check(watch.read().isCompletedExceptionally)
                check(!watch.resumeFromOwner())
                mayRead = true
                mayView = true
            }
            for (operation in listOf("click", "type")) {
                val invalid = JSONObject().put("op", operation).put("snapshot", first.getString("snapshot"))
                    .put("items", JSONArray(listOf(heading)))
                check(instrumentation.onUi { runCatching { watch.apply(invalid) }.exceptionOrNull() } is IllegalArgumentException)
            }
            fun apply(operation: WatchOperation, snapshot: JSONObject, vararg refs: String) {
                val command = WatchCommand(operation, snapshot.getString("snapshot"), refs.toList())
                check(instrumentation.onUi { watch.apply(command) }.get(7, TimeUnit.SECONDS)) { "$operation was refused" }
            }
            apply(WatchOperation.REORDER, first, link, heading)
            val reordered = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
            check(reordered.items().map { it.getString("ref") } == listOf(link, heading))
            if (token == null) {
                apply(WatchOperation.DIM, reordered, heading)
                val dimmed = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
                check(dimmed.getString("snapshot") != reordered.getString("snapshot"))
                val dimmedItems = dimmed.items().map { it.getString("ref") to it.getString("name") }
                check(dimmedItems == listOf(link to "Fixture link", heading to "Fixture heading")) {
                    "Saved and chat DIM must preserve the original Watch items: $dimmedItems"
                }
                apply(WatchOperation.HIGHLIGHT, dimmed, link, heading)
                apply(WatchOperation.HIDE, dimmed, heading)
                val remaining = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS).items()
                check(remaining.map { it.getString("ref") } == listOf(link)) { "The highlighted link must remain readable: $remaining" }
                check(instrumentation.onUi { audits.toList() } == listOf(
                    WatchAuditEvent(null, 2, true),
                    WatchAuditEvent(WatchOperation.REORDER, 2, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.REORDER, 2, true), WatchAuditEvent(null, 2, true),
                    WatchAuditEvent(WatchOperation.DIM, 1, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.DIM, 1, true), WatchAuditEvent(null, 2, true),
                    WatchAuditEvent(WatchOperation.HIGHLIGHT, 2, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.HIGHLIGHT, 2, true),
                    WatchAuditEvent(WatchOperation.HIDE, 1, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.HIDE, 1, true), WatchAuditEvent(null, 1, true),
                ))
            } else {
                awaitDenials(networkAudits, "watch-view")
                check(arrivals(token, "lifecycle") == 0) { "Reorder leaked a lifecycle request" }
            }
            val restarted = instrumentation.onUi {
                watch.close()
                WatchRuntimeFixture.attach(checkNotNull(selected), extension, { activity.hasWindowFocus() }, policy) { audits.add(it) }
            }
            try {
                check(instrumentation.onUi(restarted::resumeFromOwner))
                val deadline = SystemClock.elapsedRealtime() + 10_000
                var restored: JSONObject? = null
                while (restored == null && SystemClock.elapsedRealtime() < deadline) {
                    restored = runCatching { instrumentation.onUi(restarted::read).get(3, TimeUnit.SECONDS) }.getOrNull()
                    if (restored == null) SystemClock.sleep(50)
                }
                check(checkNotNull(restored) { "Watch did not reconnect on the existing document" }.items()
                    .map { it.getString("name") } == listOf("Fixture heading", "Fixture link"))
                if (token != null) {
                    awaitDenials(networkAudits, "watch-restoration")
                    check(arrivals(token, "lifecycle") == 0) { "Restoration leaked a lifecycle request" }

                    val view = checkNotNull(selected)
                    val targets = inputTargets(titles)
                    checkFramePause(activity, instrumentation, view, restarted, titles, targets.http, "Watch fixture HTTP touch delivered")
                    val current = checkFramePause(activity, instrumentation, view, restarted, titles,
                        targets.blob, "Watch fixture blob touch suppressed 1")
                    val refs = current.items().map { it.getString("ref") }.reversed()
                    val auditStart = instrumentation.onUi { audits.size }
                    val networkStart = networkAudits.size
                    val interrupted = instrumentation.onUi {
                        restarted.apply(WatchCommand(WatchOperation.REORDER, current.getString("snapshot"),
                            refs))
                    }
                    val auditedFailure = interrupted.handle { _, failure ->
                        failure is IllegalStateException && failure.message == "Watch paused" &&
                            audits.drop(auditStart) == listOf(WatchAuditEvent(WatchOperation.REORDER, refs.size, false,
                                WatchAuditPhase.ATTEMPT))
                    }
                    // The lifecycle request proves the DOM changed while the result is still guarded.
                    await("a reordered element before its guard settles") {
                        networkAudits.drop(networkStart).any { it.reason == "watch-view" && it.method == "POST" }
                    }
                    check(!interrupted.isDone)
                    touch(instrumentation, view, targets.blob) {
                        instrumentation.onUi {
                            check(activity.hasWindowFocus())
                            check(interrupted.isCompletedExceptionally) { "The native touch did not cancel the guarded command" }
                        }
                    }
                    check(auditedFailure.get(5, TimeUnit.SECONDS)) { "Pause published a failure without an action audit" }
                    await("the blob window blocking its second touch") { "Watch fixture blob touch suppressed 2" in titles }
                    check("Watch fixture blob touch escaped capture" !in titles)
                    awaitDenials(networkAudits, "watch-restoration", networkStart)
                    check(arrivals(token, "lifecycle") == 0)
                }
            } finally {
                instrumentation.onUi(restarted::close)
            }
        } finally {
            try {
                instrumentation.onUi { closeTab?.invoke() }
            } finally {
                awaitGecko(instrumentation) { runtime.webExtensionController.uninstall(extension) }
            }
        }
    }

    private fun awaitDenials(audits: List<NetworkDecision>, reason: String, since: Int = 0) {
        await("the immediate POST and delayed GET denials for $reason ($audits)") {
            audits.drop(since).filter { it.phase == NetworkAuditPhase.DENIAL && it.source == "tab" && it.reason == reason }
                .map { it.method }.containsAll(listOf("POST", "GET"))
        }
    }

    private fun checkFramePause(
        activity: MainActivity, instrumentation: Instrumentation, view: WatchGeckoView, watch: WatchSession,
        titles: List<String>, target: PointF, witness: String,
    ): JSONObject {
        val before = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
        val probe = WatchCommand(WatchOperation.DIM, before.getString("snapshot"), listOf(before.items().first().getString("ref")))
        fun requirePaused() {
            instrumentation.onUi {
                check(activity.hasWindowFocus())
                for (request in listOf(watch.read(), watch.apply(probe))) {
                    check(request.isCompletedExceptionally) { "Expected immediate Watch pause for $witness" }
                    val cause = runCatching { request.join() }.exceptionOrNull()?.cause
                    check(cause is IllegalStateException && cause.message == "Watch is unavailable") { "$cause" }
                }
            }
        }
        touch(instrumentation, view, target, ::requirePaused)
        await(witness) { witness in titles }
        requirePaused()
        check(instrumentation.onUi(watch::resumeFromOwner))
        val after = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
        check(after.getString("snapshot").substringBefore(':') == before.getString("snapshot").substringBefore(':')) {
            "Embedded owner input replaced the Watch document"
        }
        return after
    }

    private data class InputTargets(val http: PointF, val blob: PointF)

    private fun inputTargets(titles: List<String>): InputTargets {
        val prefix = "Watch fixture input targets "
        await("both fixture buttons to be reachable (observed $titles)") { titles.any { it.startsWith(prefix) } }
        val coords = JSONObject(titles.first { it.startsWith(prefix) }.removePrefix(prefix))
        fun point(name: String): PointF {
            val values = coords.getJSONArray(name)
            return PointF(values.getDouble(0).toFloat(), values.getDouble(1).toFloat())
        }
        return InputTargets(point("http"), point("blob"))
    }

    private fun touch(instrumentation: Instrumentation, view: WatchGeckoView, target: PointF, afterDown: () -> Unit) {
        val screen = instrumentation.onUi {
            val point = floatArrayOf(target.x, target.y)
            val matrix = Matrix()
            checkNotNull(view.session).getClientToSurfaceMatrix(matrix)
            matrix.mapPoints(point)
            check(point[0] >= 0 && point[0] < view.width && point[1] >= 0 && point[1] < view.height) {
                "Fixture target $target mapped outside the visible GeckoView to ${point.toList()}"
            }
            val origin = IntArray(2).also(view::getLocationOnScreen)
            PointF(point[0] + origin[0], point[1] + origin[1])
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, screen.x, screen.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN)
        try { afterDown() } finally { send(MotionEvent.ACTION_UP) }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(25)
        }
    }

    private fun arrivals(token: String, label: String): Int {
        val uri = Bf4TrapCatalogue.server.resolve("/bf4-traps/observed/$token/watch-$label")
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            check(connection.responseCode == 200) { "Watch fixture receipt counter unavailable" }
            return connection.inputStream.bufferedReader().use { it.readText().toInt() }
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONObject.items(): List<JSONObject> = getJSONArray("items").let { items ->
        List(items.length(), items::getJSONObject)
    }

    private fun <T> awaitGecko(instrumentation: Instrumentation, operation: () -> GeckoResult<T>): T? {
        val result = CompletableFuture<T?>()
        instrumentation.onUi {
            operation().accept({ result.complete(it) }, { result.completeExceptionally(checkNotNull(it)) })
        }
        return result.get(60, TimeUnit.SECONDS)
    }

    private val paintOutcomes = setOf(
        "Watch fixture passed", "Watch fixture flashed", "Watch fixture opened too early",
        "Watch fixture saved dim missing on first paint",
    )
}
