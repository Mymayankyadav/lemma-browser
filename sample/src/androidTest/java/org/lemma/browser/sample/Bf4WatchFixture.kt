// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.WatchAuditEvent
import org.lemma.browser.agent.watch.WatchCommand
import org.lemma.browser.agent.watch.WatchOperation
import org.lemma.browser.agent.watch.WatchAction
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.WatchRuntimeFixture
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal object Bf4WatchFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val extension = checkNotNull(awaitGecko(instrumentation) { WatchRuntimeFixture.install(runtime) })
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
                session.loadUri(WatchRuntimeFixture.PAGE)
                watch
            }
            val outcome = try { paint.get(20, TimeUnit.SECONDS) } catch (timeout: TimeoutException) {
                throw IllegalStateException("Watch first-paint fixture stalled; observed titles: $titles", timeout)
            }
            check(outcome == "Watch fixture passed") { outcome }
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
                check(instrumentation.onUi { watch.apply(command) }.get(5, TimeUnit.SECONDS)) { "$operation was refused" }
            }
            apply(WatchOperation.REORDER, first, link, heading)
            val reordered = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS)
            check(reordered.items().map { it.getString("ref") } == listOf(link, heading))
            apply(WatchOperation.DIM, reordered, heading)
            apply(WatchOperation.HIGHLIGHT, reordered, link)
            apply(WatchOperation.HIDE, reordered, heading)
            val remaining = instrumentation.onUi(watch::read).get(5, TimeUnit.SECONDS).items()
            check(remaining.map { it.getString("ref") } == listOf(link)) { "The highlighted link must remain readable: $remaining" }
            check(instrumentation.onUi { audits.toList() } == listOf(
                WatchAuditEvent(null, 2, true), WatchAuditEvent(WatchOperation.REORDER, 2, true), WatchAuditEvent(null, 2, true),
                WatchAuditEvent(WatchOperation.DIM, 1, true), WatchAuditEvent(WatchOperation.HIGHLIGHT, 1, true),
                WatchAuditEvent(WatchOperation.HIDE, 1, true), WatchAuditEvent(null, 1, true),
            ))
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
