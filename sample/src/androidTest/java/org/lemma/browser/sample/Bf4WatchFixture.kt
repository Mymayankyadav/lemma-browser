// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.WatchAuditEvent
import org.lemma.browser.agent.watch.WatchAuditPhase
import org.lemma.browser.agent.watch.WatchCommand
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
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal object Bf4WatchFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) = run(activity, instrumentation, null)

    @JvmStatic
    fun guardLifecycle(activity: MainActivity, instrumentation: Instrumentation) =
        run(activity, instrumentation, UUID.randomUUID().toString().replace("-", ""))

    private fun run(activity: MainActivity, instrumentation: Instrumentation, token: String?) {
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val networkAudits = CopyOnWriteArrayList<NetworkDecision>()
        val extension = checkNotNull(awaitGecko(instrumentation) { WatchRuntimeFixture.install(runtime) { networkAudits.add(it) } })
        check(!extension.metaData.allowedInPrivateBrowsing)
        val paint = CompletableFuture<String>()
        val titles = CopyOnWriteArrayList<String>()
        val audits = mutableListOf<WatchAuditEvent>()
        var mayRead = true
        var mayView = true
        val policy = WatchPolicy { origin, action ->
            origin.value == "https://watch.fixture.invalid" && if (action == WatchAction.READ) mayRead else mayView
        }
        instrumentation.onUi {
            val privateTab = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).build())
            check(runCatching { WatchRuntimeFixture.attach(privateTab, extension, { true }, policy) { } }
                .exceptionOrNull() is IllegalArgumentException)
        }
        var closeTab: (() -> Unit)? = null
        var selected: GeckoSession? = null
        try {
            val watch = instrumentation.onUi {
                val view = GeckoView(activity)
                val session = GeckoSession()
                selected = session
                session.contentDelegate = object : GeckoSession.ContentDelegate {
                    override fun onTitleChange(session: GeckoSession, title: String?) {
                        if (title != null) titles.add(title)
                        if (title != null && title in paintOutcomes) paint.complete(title)
                    }
                }
                val watch = WatchRuntimeFixture.attach(session, extension, view::hasWindowFocus, policy) { audits.add(it) }
                closeTab = {
                    watch.close()
                    view.releaseSession()
                    if (session.isOpen) session.close()
                }
                activity.setContentView(view)
                session.open(runtime)
                view.setSession(session)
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
            check(instrumentation.onUi(watch::resumeFromOwner))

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
                apply(WatchOperation.HIGHLIGHT, reordered, link)
                apply(WatchOperation.HIDE, reordered, heading)
                val remaining = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS).items()
                check(remaining.map { it.getString("ref") } == listOf(link)) { "The highlighted link must remain readable: $remaining" }
                check(instrumentation.onUi { audits.toList() } == listOf(
                    WatchAuditEvent(null, 2, true),
                    WatchAuditEvent(WatchOperation.REORDER, 2, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.REORDER, 2, true), WatchAuditEvent(null, 2, true),
                    WatchAuditEvent(WatchOperation.DIM, 1, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.DIM, 1, true),
                    WatchAuditEvent(WatchOperation.HIGHLIGHT, 1, false, WatchAuditPhase.ATTEMPT),
                    WatchAuditEvent(WatchOperation.HIGHLIGHT, 1, true),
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

                    val beforeInput = instrumentation.onUi(restarted::read).get(5, TimeUnit.SECONDS)
                    touchInputFrame(instrumentation)
                    awaitFramePause(activity, instrumentation, restarted)
                    check(instrumentation.onUi(restarted::resumeFromOwner))
                    val current = instrumentation.onUi(restarted::read).get(5, TimeUnit.SECONDS)
                    check(current.getString("snapshot").substringBefore(':') == beforeInput.getString("snapshot").substringBefore(':')) {
                        "Embedded owner input replaced the Watch document"
                    }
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
                    instrumentation.onUi(restarted::pause)
                    check(auditedFailure.get(5, TimeUnit.SECONDS)) { "Pause published a failure without an action audit" }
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

    private fun awaitDenials(audits: List<NetworkDecision>, reason: String) {
        await("the immediate POST and delayed GET denials for $reason ($audits)") {
            audits.filter { it.phase == NetworkAuditPhase.DENIAL && it.source == "tab" && it.reason == reason }
                .map { it.method }.containsAll(listOf("POST", "GET"))
        }
    }

    private fun awaitFramePause(activity: MainActivity, instrumentation: Instrumentation, watch: WatchSession) {
        await("embedded owner input pauses Watch while the activity keeps focus") {
            val (read, refused) = instrumentation.onUi {
                check(activity.hasWindowFocus())
                watch.read().let { it to it.isCompletedExceptionally }
            }
            try {
                read.get(5, TimeUnit.SECONDS)
                false
            } catch (error: ExecutionException) {
                val expected = if (refused) "Watch is unavailable" else "Watch paused"
                check(error.cause is IllegalStateException && error.cause?.message == expected) { "Unexpected Watch failure: $error" }
                refused
            }
        }
    }

    private fun touchInputFrame(instrumentation: Instrumentation) {
        val bounds = Rect()
        await("the embedded input target") {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            val target = root.findAccessibilityNodeInfosByText("Watch frame input").firstOrNull {
                it.isVisibleToUser && it.isClickable && (it.text?.toString() == "Watch frame input" ||
                    it.contentDescription?.toString() == "Watch frame input")
            } ?: return@await false
            target.getBoundsInScreen(bounds)
            val window = Rect()
            root.getBoundsInScreen(window)
            bounds.intersect(window)
        }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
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

    private val paintOutcomes = setOf("Watch fixture passed", "Watch fixture flashed", "Watch fixture opened too early")
}
