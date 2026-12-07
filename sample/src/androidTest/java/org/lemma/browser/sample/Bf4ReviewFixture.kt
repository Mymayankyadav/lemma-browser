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
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object Bf4ReviewFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        withSeat(activity, instrumentation, URI(ReviewRuntimeFixture.PAGE)) { browser, runner, audits ->
            val before = snapshot(instrumentation, browser)
            check(before.entries().none { it.optString("name") == "Review your order" })
            val steps = listOf(click(before, "Open summary"), click(before, "Mark fixture"))
            check(instrumentation.onUi(runner::giveBack))
            val results = instrumentation.onUi { runner.run(steps) }.get(30, TimeUnit.SECONDS)
            check(results.single().outcome == StepOutcome.APPLIED) { "Only the summary step should apply, got $results" }
            check(instrumentation.onUi { runner.state.mode } == DriveMode.YOUR_TURN)
            check(instrumentation.onUi { audits.map { it.kind to it.outcome } } == listOf(
                StepKind.CLICK to StepOutcome.APPLIED,
                StepKind.READ_MAP to StepOutcome.YOUR_TURN,
            ))
            check(instrumentation.onUi { audits.last().origin } == "http://127.0.0.1:8765")
            val names = snapshot(instrumentation, browser).entries().map { it.optString("name") }
            check("Review your order" in names && "Fixture unchanged" in names && "Fixture marked" !in names)
        }
    }

    @JvmStatic
    fun checkout(activity: MainActivity, instrumentation: Instrumentation) {
        withSeat(activity, instrumentation, URI(ReviewRuntimeFixture.CHECKOUT)) { browser, runner, audits ->
            val before = snapshot(instrumentation, browser)
            check(before.entries().none { it.optString("name") == "Review your order" })
            check(instrumentation.onUi(runner::giveBack))
            val step = click(before, "Open summary")
            val result = instrumentation.onUi { runner.run(listOf(step)) }.get(30, TimeUnit.SECONDS).single()
            check(result.outcome == StepOutcome.YOUR_TURN)
            check(instrumentation.onUi { audits.map { it.kind to it.outcome } } == listOf(StepKind.CLICK to StepOutcome.YOUR_TURN))
            check(instrumentation.onUi { audits.single().origin } == null)
            check(snapshot(instrumentation, browser).entries().none { it.optString("name") == "Review your order" })
        }
    }

    @JvmStatic
    fun guardDeniesRead(activity: MainActivity, instrumentation: Instrumentation) {
        withSeat(activity, instrumentation, URI(ReviewRuntimeFixture.PAGE), allowReviewRead = false) { browser, runner, audits ->
            val before = snapshot(instrumentation, browser)
            check(instrumentation.onUi(runner::giveBack))
            val step = click(before, "Open summary")
            val result = instrumentation.onUi { runner.run(listOf(step)) }.get(30, TimeUnit.SECONDS).single()
            check(result.outcome == StepOutcome.BLOCKED)
            check(instrumentation.onUi { audits.single().outcome == StepOutcome.BLOCKED && audits.single().origin == null })
            check(snapshot(instrumentation, browser).entries().none { it.optString("name") == "Review your order" })
        }
    }

    private fun withSeat(
        activity: MainActivity,
        instrumentation: Instrumentation,
        fixture: URI,
        allowReviewRead: Boolean = true,
        exercise: (GeckoDriveBrowser, ClassifiedStepRunner, List<DriveAuditEvent>) -> Unit,
    ) {
        val (runtime, extension) = installPageMapper(activity, instrumentation)
        val audits = mutableListOf<DriveAuditEvent>()
        lateinit var browser: GeckoDriveBrowser
        lateinit var lifecycle: DriveLifecycle
        lateinit var runner: ClassifiedStepRunner
        instrumentation.onUi {
            val view = DriveGeckoView(activity)
            lifecycle = DriveLifecycle(activity, view) { runner.pause(it) }
            browser = GeckoDriveBrowser(view, runtime, extension, lifecycle::isAvailable, { it == fixture }, { false })
            runner = ReviewRuntimeFixture.runner(browser, fixture, allowReviewRead) { audits.add(it) }
            activity.setContentView(view)
        }
        try {
            instrumentation.onUi { browser.openOwnerPage(fixture) }
            exercise(browser, runner, audits)
        } finally {
            instrumentation.onUi {
                runner.stop()
                lifecycle.close()
                browser.close()
            }
        }
    }

    private fun click(page: JSONObject, name: String): DriveStep.Click {
        val button = page.entries().single { it.optString("role") == "button" && it.optString("name") == name }
        return DriveStep.Click(ElementRef(page.getString("id"), button.getString("ref")))
    }

    fun installPageMapper(activity: MainActivity, instrumentation: Instrumentation): Pair<GeckoRuntime, WebExtension> {
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val installed = CompletableFuture<WebExtension>()
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        return runtime to installed.get(90, TimeUnit.SECONDS)
    }

    fun snapshot(
        instrumentation: Instrumentation,
        browser: GeckoDriveBrowser,
        title: String = "Classified Drive review fixture",
    ): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val result = runCatching {
                instrumentation.onUi { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
            }.getOrNull()
            if (result?.optString("title") == title) return result
            SystemClock.sleep(100)
        }
        error("Drive fixture did not load: $title")
    }

    private fun JSONObject.entries(): List<JSONObject> {
        val elements = getJSONArray("elements")
        return List(elements.length(), elements::getJSONObject)
    }
}
