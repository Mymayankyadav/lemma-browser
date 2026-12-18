// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.approvals.GeckoDriveSeat
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.B48WaitSeatFixture
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.R
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object B48WaitBarFixture {
    @JvmStatic
    fun run(activity: MainActivity, test: Instrumentation) = fixture(activity, test) { runtime, extension ->
        val seat = test.onUi { B48WaitSeatFixture.open(activity, runtime, extension) }
        try {
            test.onUi { activity.setContentView(seat.view) }
            verify(activity, test, seat.view, { seat.showSetup(it) { true } }, { seat.read() }, seat::run)
        } finally {
            test.onUi { seat.close() }
        }
    }

    @JvmStatic
    fun ordinary(activity: MainActivity, test: Instrumentation) = fixture(activity, test) { runtime, extension ->
        Bf4PasskeyTlsFixture().use { tls ->
            tls.verifyHandshake()
            val page = tls.registerPage(URI("http://127.0.0.1:8766/wait-bar"))
            val origin = checkNotNull(Origin.parse(tls.origin.toString()))
            val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
                .bufferedReader().use { RuleDefaults.parse(it.readText() + "  ${origin.value}: general\n") }
            val policy = DriveRulePolicy(RuleEngine(defaults), inputs = { source, action ->
                if (source != origin || action != ActionClass.READ) null else DriveRuleInputs(
                    RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision,
                        source, action, Preset.STANDARD), approvedInSetup = true)
            }) { ActionClass.READ }
            val loaded = CompletableFuture<Unit>()
            val seat = test.onUi {
                GeckoDriveSeat(activity, runtime, extension, page, LemmaTokens.warmPaper, policy,
                    guard = { context ->
                        CompletableFuture.completedFuture(if (context.page != page) null else object : GuardLease {
                            override fun finish() = CompletableFuture.completedFuture(true)
                            override fun cancel() = Unit
                        })
                    }, audit = {}, allowsUri = { it == page }, receiveDownload = { false },
                    onTabSession = { _, session -> tls.attachCertificate(session, page, "Bar fixture", loaded) },
                    onStop = {})
            }
            try {
                test.onUi { activity.setContentView(seat.view) }
                loaded.get(45, TimeUnit.SECONDS)
                verify(activity, test, seat.view, { seat.showSetup(it) { true } }, { seat.read() }, seat::run)
            } finally {
                test.onUi { seat.close() }
            }
        }
    }

    private fun fixture(activity: MainActivity, test: Instrumentation, body: (GeckoRuntime, WebExtension) -> Unit) {
        val runtime = test.onUi { DriveRuntimeFixture.runtime(activity) }
        val installed = CompletableFuture<WebExtension>()
        test.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val html = """
            <!doctype html><title>Bar fixture</title>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body { padding: 24px } button { font: 18px system-ui; padding: 12px; margin: 8px }</style>
            <button type="button" id="first" aria-label="First">First</button>
            <button type="button" aria-label="Second">Second</button>
            <script>
              const first = document.getElementById('first');
              // Android's setup sheet may own window focus while this document loads.
              // Establish the DOM recipient now, without waiting for a window focus event.
              first.focus();
            </script>
        """.trimIndent()
        B48HardSitesFixture.FramePage(8766, html).use {
            body(runtime, extension)
        }
    }

    private fun verify(
        activity: MainActivity, test: Instrumentation, view: View, setup: (DriveSetupRequest) -> Unit,
        read: () -> CompletableFuture<MappedPage>, runBatch: (List<DriveStep>) -> CompletableFuture<List<StepResult>>,
    ) {
        val task = "Check the bar"
        test.onUi {
            setup(DriveSetupRequest("Claude", "Local fixture", task,
                listOf(DriveSetupPreset("standard", "Standard", emptyList())), "standard"))
        }
        test.onUi {
            check(view.visibleViews().single {
                it.contentDescription?.toString() == "Start Claude's drive session"
            }.performClick())
        }
        // The setup button can own Android focus even after the page has loaded.
        // Tab needs both the mounted GeckoView and a focused recipient in its document.
        val gecko = test.onUi {
            view.visibleViews().filterIsInstance<DriveGeckoView>().single().also {
                check(it.requestFocus()) { "Mounted GeckoView refused focus" }
            }
        }
        var readiness = ""
        await("loaded fixture with First focused", { readiness }) {
            val result = runCatching { test.onUi { read() }.get(4, TimeUnit.SECONDS).data }
            val page = result.getOrNull()
            val elements = page?.optJSONArray("elements")
            val loaded = page?.optString("title") == "Bar fixture"
            val first = elements != null && (0 until elements.length()).any { index ->
                val entry = elements.getJSONObject(index)
                entry.optString("name") == "First" && entry.optJSONObject("states")?.optBoolean("focused") == true
            }
            val native = test.onUi { gecko.isFocused }
            // Report only the failing condition, never page text or an exception message.
            val error = result.exceptionOrNull()?.let { (it.cause ?: it).javaClass.simpleName }
            readiness = "read=${error ?: "ok"} title=$loaded elements=${elements?.length()} first=$first native=$native"
            loaded && first && native
        }
        fun bandStartsWith(prefix: String) = test.onUi {
            view.visibleViews().filterIsInstance<TextView>().any {
                it.text.startsWith("$prefix · ")
            }
        }
        check(bandStartsWith(task))
        val key = activity.getString(R.string.b48_press_key, DriveKey.TAB.wireName)
        val wait = activity.getString(R.string.b48_wait)
        val batch = test.onUi { runBatch(listOf(DriveStep.Key(DriveKey.TAB), DriveStep.Wait(2000))) }
        fun dispatched(prefix: String): Boolean {
            if (bandStartsWith("$prefix · $task")) return true
            check(!batch.isDone) {
                "Missing mounted label for $prefix. Batch ended with " +
                    batch.join().joinToString { "${it.kind}=${it.outcome} (${it.code})" }
            }
            return false
        }
        await("dispatched Tab") { dispatched(key) }
        await("Wait replacing Tab") { dispatched(wait) }
        check(!bandStartsWith("$key · $task"))
        await("restored task detail") { bandStartsWith(task) }
        check(!bandStartsWith("$wait · $task"))
        check(batch.get(30, TimeUnit.SECONDS).map { it.outcome } ==
            listOf(StepOutcome.APPLIED, StepOutcome.APPLIED))
    }

    private fun View.visibleViews(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@visibleViews)
        if (this@visibleViews is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).visibleViews())
        }
    }

    private fun await(description: String, details: () -> String = { "" }, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline) {
                "Timed out waiting for $description" + details().let { if (it.isEmpty()) "" else " ($it)" }
            }
            SystemClock.sleep(20)
        }
    }
}
