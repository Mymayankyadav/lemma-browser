// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import org.json.JSONObject
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.ReviewRuntimeFixture
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object Bf4ReviewFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val installed = CompletableFuture<WebExtension>()
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val fixture = URI(ReviewRuntimeFixture.PAGE)
        val audits = mutableListOf<DriveAuditEvent>()
        lateinit var browser: GeckoDriveBrowser
        lateinit var lifecycle: DriveLifecycle
        lateinit var runner: ClassifiedStepRunner
        instrumentation.onUi {
            val view = DriveGeckoView(activity)
            lifecycle = DriveLifecycle(activity, view) { runner.pause(it) }
            browser = GeckoDriveBrowser(view, runtime, extension, lifecycle::isAvailable, { it == fixture }, { false })
            runner = ReviewRuntimeFixture.runner(browser) { audits.add(it) }
            activity.setContentView(view)
            browser.openOwnerPage(fixture)
        }
        try {
            val before = snapshot(instrumentation, browser)
            check(before.entries().none { it.optString("name") == "Review your order" })
            fun click(name: String): DriveStep.Click {
                val button = before.entries().single { it.optString("role") == "button" && it.optString("name") == name }
                return DriveStep.Click(ElementRef(before.getString("id"), button.getString("ref")))
            }
            check(instrumentation.onUi(runner::giveBack))
            val results = instrumentation.onUi { runner.run(listOf(click("Open summary"), click("Mark fixture"))) }
                .get(30, TimeUnit.SECONDS)
            check(results.single().outcome == StepOutcome.APPLIED) { "Only the summary step should apply, got $results" }
            check(instrumentation.onUi { runner.state.mode } == DriveMode.YOUR_TURN)
            check(instrumentation.onUi { audits.map { it.kind to it.outcome } } == listOf(
                StepKind.CLICK to StepOutcome.APPLIED,
                StepKind.READ_MAP to StepOutcome.YOUR_TURN,
            ))
            val names = snapshot(instrumentation, browser).entries().map { it.optString("name") }
            check("Review your order" in names && "Fixture unchanged" in names && "Fixture marked" !in names)
        } finally {
            instrumentation.onUi {
                runner.stop()
                lifecycle.close()
                browser.close()
            }
        }
    }

    private fun snapshot(instrumentation: Instrumentation, browser: GeckoDriveBrowser): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val result = runCatching {
                instrumentation.onUi { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
            }.getOrNull()
            if (result?.optString("title") == "Classified Drive review fixture") return result
            SystemClock.sleep(100)
        }
        error("The classified Drive fixture did not load")
    }

    private fun JSONObject.entries(): List<JSONObject> {
        val elements = getJSONArray("elements")
        return List(elements.length(), elements::getJSONObject)
    }
}
