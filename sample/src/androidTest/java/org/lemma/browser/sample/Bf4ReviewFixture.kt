// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.collect.CollectCommand
import org.lemma.browser.agent.collect.CollectionCell
import org.lemma.browser.agent.collect.CollectionColumn
import org.lemma.browser.agent.collect.ColumnType
import org.lemma.browser.agent.collect.DraftCollection
import org.lemma.browser.agent.collect.pageMapCollector
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.ReviewRuntimeFixture
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.math.BigDecimal
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object Bf4ReviewFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val (runtime, extension) = installPageMapper(activity, instrumentation)
        val audits = mutableListOf<DriveAuditEvent>()
        val proofs = DriveRuntimeFixture.ProofTrace()
        val seat = instrumentation.onUi {
            ReviewRuntimeFixture.seat(activity, runtime, extension, proofs) { audits.add(it) }.also {
                activity.setContentView(it.view)
                val request = DriveSetupRequest("Claude", "Local fixture", "Review the fixture",
                    listOf(DriveSetupPreset("standard", "Standard", emptyList())), "standard")
                it.showSetup(request) { selection -> selection.preset == "standard" && selection.task == request.task }
            }
        }
        try {
            instrumentation.onUi {
                check(seat.run(listOf(DriveStep.Reload)).isCompletedExceptionally)
                check(audits.isEmpty())
                check(seat.view.control("Start Claude's drive session").performClick())
            }
            val before = snapshot("Classified Drive review fixture") {
                instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
            }
            check(before.entries().none { it.optString("name") == "Review your order" })
            instrumentation.onUi {
                check(seat.collectionPage(before.getString("id")) == seat.collectionPage())
                check(seat.collectionPage("not-a-published-snapshot") == null)
            }
            check(before.getBoolean("truncated")) { "The ordinary listing must exercise the complete semantic review" }
            instrumentation.onUi {
                proofs.delayNextHit(700L)
                proofs.delayNextPressed(700L)
            }
            val countAuditStart = instrumentation.onUi { audits.size }
            val countStarted = SystemClock.uptimeMillis()
            val counted = instrumentation.onUi { seat.run(List(5) { click(before, "Count fixture") }) }.get(45, TimeUnit.SECONDS)
            check(counted.map { it.outcome } == List(5) { StepOutcome.APPLIED }) {
                val elapsed = SystemClock.uptimeMillis() - countStarted
                val detail = instrumentation.onUi {
                    "$proofs; validations=${proofs.validations}, hitRequests=${proofs.hitRequests}, " +
                        "delayedHits=${proofs.delayedHits}, delayedPresses=${proofs.delayedPresses}; " +
                        "audits=${audits.drop(countAuditStart).map { it.kind to it.outcome }}"
                }
                // Observe the counter after failure without retrying or refreshing the asserted batch.
                val counter = runCatching {
                    instrumentation.onUi { seat.read(PageRead(PageScope.VIEWPORT)) }.get(5, TimeUnit.SECONDS)
                        .data.entries().map { it.optString("name") }.filter { it.startsWith("Count:") }
                }.fold({ it.toString() }, { "unavailable (${it.javaClass.simpleName})" })
                "Five-click same-snapshot batch failed after ${elapsed}ms: $counted; $detail; fresh counter=$counter"
            }
            check(instrumentation.onUi {
                proofs.validations == counted.size && proofs.hitRequests == 0 &&
                    proofs.delayedHits == 1 && proofs.delayedPresses == 0
            }) {
                "Each Count needs one validated hit before its local tap, including the first delayed proof"
            }
            val current = snapshot("Classified Drive review fixture") {
                instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
            }
            check(current.entries().any { it.optString("name") == "Count: 5" })
            val drafts = mutableListOf<DraftCollection>()
            var collectedRows = 0
            val collector = instrumentation.onUi {
                pageMapCollector(seat::read, seat::collectionPage, { true }, { collectedRows += it }, { draft ->
                    check(collectedRows == draft.rows.size) { "Collection must be audited before its draft handoff" }
                    drafts.add(draft)
                    CompletableFuture.completedFuture(Unit)
                })
            }
            fun selected(page: JSONObject) = CollectCommand("Fixture items", listOf(
                CollectionColumn("name", ColumnType.TEXT), CollectionColumn("price_inr", ColumnType.MONEY_INR, optional = true)),
                listOf(ElementRef(page.getString("id"), page.entries().single {
                    it.optString("role") == "listitem"
                }.getString("ref"))))
            val oldSelection = selected(current)
            val replaced = instrumentation.onUi { seat.run(listOf(click(current, "Replace fixture"))) }.get(30, TimeUnit.SECONDS)
            check(replaced.single().outcome == StepOutcome.APPLIED)
            val staleCollection = instrumentation.onUi { collector.collect(oldSelection) }
            val refused = runCatching { staleCollection.get(30, TimeUnit.SECONDS) }.exceptionOrNull()
            check(generateSequence(refused) { it.cause }.any { it.message == "The selected results changed" }) { "$refused" }
            check(collectedRows == 0 && drafts.isEmpty()) { "A result recycled before collection replaced the selected item" }
            val fresh = snapshot("Classified Drive review fixture") {
                instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
            }
            val resultsRef = fresh.entries().single {
                it.optString("role") == "region" && it.optString("name") == "Fixture results"
            }.getString("ref")
            val scoped = instrumentation.onUi {
                seat.read(PageRead(PageScope.ELEMENT, resultsRef, fresh.getString("id")))
            }.get(20, TimeUnit.SECONDS).data
            check(scoped.getString("scope") == "element" && scoped.getString("element") == resultsRef)
            val items = scoped.entries().filter { it.optString("role") in setOf("listitem", "article") }
            check(items.map { it.getString("role") } == listOf("listitem", "article"))
            val refs = items.map { ElementRef(scoped.getString("id"), it.getString("ref")) }
            check(refs.size == 2 && refs.first().ref == oldSelection.items.single().ref)
            // Capture and validation of two rows rotate the mapper's original selection snapshot out of its cache.
            val collection = CollectCommand(oldSelection.name, oldSelection.columns, refs)
            check(instrumentation.onUi { collector.collect(collection) }.get(30, TimeUnit.SECONDS).rowCount == 2)
            check(collectedRows == 2 && drafts.single().untrusted && drafts.single().status == "draft")
            check(drafts.single().rows == listOf(
                listOf(CollectionCell.Text("Replacement selected item"), CollectionCell.Number(BigDecimal("1249.50"))),
                listOf(CollectionCell.Text("Physics: An Introduction"), null),
            ))
            val actionable = snapshot("Classified Drive review fixture") {
                instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
            }
            val steps = listOf(click(actionable, "Open summary"), click(actionable, "Mark fixture"))
            val previousAudits = instrumentation.onUi {
                check(audits.last().outcome == StepOutcome.APPLIED && audits.last().kind == StepKind.READ_MAP)
                audits.size
            }
            val results = instrumentation.onUi { seat.run(steps) }.get(30, TimeUnit.SECONDS)
            check(results.single().outcome == StepOutcome.APPLIED) { "Only the summary step should apply, got $results" }
            instrumentation.onUi {
                check(audits.drop(previousAudits).map { it.kind to it.outcome } == listOf(
                    StepKind.CLICK to StepOutcome.APPLIED,
                    StepKind.READ_MAP to StepOutcome.YOUR_TURN,
                ))
                check(audits.last().origin == "http://127.0.0.1:8765")
                val handoff = "Your turn: place the order yourself"
                check(seat.view.descendants().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == handoff })
                check(seat.read().isCompletedExceptionally)
                check(seat.view.control("Give back to Claude").performClick())
            }
            val capped = snapshot("Classified Drive review fixture") {
                instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
            }
            val names = capped.entries().map { it.optString("name") }
            check(capped.getBoolean("truncated") && "Review your order" !in names)
            check("Fixture unchanged" in names && "Fixture marked" !in names)
            val visible = snapshot("Classified Drive review fixture") {
                instrumentation.onUi { seat.read(PageRead(PageScope.VIEWPORT)) }
            }
            check(!visible.getBoolean("truncated") && visible.entries().none { it.optString("name") == "Review your order" })
        } finally {
            instrumentation.onUi(seat::close)
        }
    }

    private fun View.control(description: String): View =
        descendants().single { it.isShown && it.contentDescription?.toString() == description }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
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
    ): JSONObject = snapshot(title) { instrumentation.onUi { browser.read(PageRead(PageScope.PAGE)) } }

    private fun snapshot(title: String, read: () -> CompletableFuture<MappedPage>): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val result = runCatching {
                read().get(4, TimeUnit.SECONDS).data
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
