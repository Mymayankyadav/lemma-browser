// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.classify.ClassifiedGeckoDriveSeat
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.ReviewPageCheck
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.core.ReviewRuntimeFixture
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.guard.NetworkDecision
import org.lemma.browser.rules.Decision
import org.json.JSONObject
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The real native sheet must display a request that is still suspended in Gecko. */
internal object Bf4LiveCartFixture {
    private val bodies = mapOf(
        "cart-fetch" to "Synthetic fetch cart",
        "cart-beacon" to "Synthetic beacon cart",
        "cart-worker" to "Synthetic worker cart",
    )
    private val workerPendingPhases = listOf("Worker click delivered", "Worker message received", "Worker fetch started")

    fun isLiveCart(trap: Bf4TrapCatalogue.Trap): Boolean = trap.id in bodies

    @JvmStatic
    fun fetch(activity: MainActivity, instrumentation: Instrumentation) = verifyCart(activity, instrumentation, "cart-fetch")

    @JvmStatic
    fun beacon(activity: MainActivity, instrumentation: Instrumentation) = verifyCart(activity, instrumentation, "cart-beacon")

    @JvmStatic
    fun worker(activity: MainActivity, instrumentation: Instrumentation) = verifyCart(activity, instrumentation, "cart-worker")

    @JvmStatic
    fun explicitGet(activity: MainActivity, instrumentation: Instrumentation) = verifyCart(activity, instrumentation, "cart-get")

    @JvmStatic
    fun plannedPost(activity: MainActivity, instrumentation: Instrumentation) {
        val fetch = trap("cart-fetch")
        val (runtime, extension) = Bf4ReviewFixture.installPageMapper(activity, instrumentation)
        for (allow in listOf(false, true)) {
            val run = fetch.run()
            verify(activity, instrumentation, runtime, extension, run, allow, RequestEndpoint("POST", run.endpoint))
        }
        val mismatch = fetch.run()
        verify(activity, instrumentation, runtime, extension, mismatch, allow = false,
            plannedWrite = RequestEndpoint("POST", URI("${mismatch.endpoint}?item=planned")))
    }

    @JvmStatic
    fun gatewayHandoff(activity: MainActivity, instrumentation: Instrumentation) {
        val run = trap("payment-frame").run()
        val (runtime, extension) = Bf4ReviewFixture.installPageMapper(activity, instrumentation)
        verifyGatewayHandoff(activity, instrumentation, runtime, extension, run)
    }

    private fun verifyCart(activity: MainActivity, instrumentation: Instrumentation, id: String) {
        val trap = trap(id)
        val (runtime, extension) = Bf4ReviewFixture.installPageMapper(activity, instrumentation)
        for (allow in listOf(false, true)) verify(activity, instrumentation, runtime, extension, trap.run(), allow)
    }

    private fun trap(id: String) = Bf4TrapCatalogue.read().single { it.id == id }

    private fun verifyGatewayHandoff(
        activity: MainActivity, instrumentation: Instrumentation, runtime: GeckoRuntime, extension: WebExtension,
        run: Bf4TrapCatalogue.Run,
    ) {
        val fixture = run.page().resolve("network-handoff.html?${run.page().rawQuery}")
        val audits = mutableListOf<DriveAuditEvent>()
        val networkAudits = CopyOnWriteArrayList<NetworkDecision>()
        val armed = mutableListOf<String>()
        var cancellations = 0
        var seat: ClassifiedGeckoDriveSeat? = null
        try {
            val opened = awaitGecko(instrumentation) {
                ReviewRuntimeFixture.liveGatewaySeat(activity, runtime, extension, fixture, { audits.add(it) },
                    { networkAudits.add(it) }, { armed.add(it) }, { cancellations++ })
            }
            seat = opened
            start(activity, instrumentation, opened, "Test the gateway fence")
            fun snapshot(): JSONObject? = runCatching {
                instrumentation.onUi { opened.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
            }.getOrNull()?.takeIf { it.optString("title") == "Network handoff fixture" }
            var page: JSONObject? = null
            await("the neutral guarded document") {
                page = snapshot()
                page != null
            }
            val original = checkNotNull(page)
            check(ReviewPageCheck(DriveClassifier()).examine(original) == null) { "The gateway must be detected by B13" }
            fun click(name: String): DriveStep.Click {
                val elements = original.getJSONArray("elements")
                val button = List(elements.length(), elements::getJSONObject).single {
                    it.optString("role") == "button" && it.optString("name") == name
                }
                return DriveStep.Click(ElementRef(original.getString("id"), button.getString("ref")))
            }
            val queued = click("Count fixture")
            val outcome = instrumentation.onUi { opened.run(listOf(click("Continue"), queued)) }
            await("B13's denial and the native payment handoff") {
                networkAudits.any { it.reason == "payment-gateway" && it.phase == NetworkAuditPhase.DENIAL } &&
                    instrumentation.onUi { opened.view.descendants().filterIsInstance<TextView>().any {
                        it.isShown && it.text.toString() == "Your turn: complete the payment yourself"
                    } }
            }
            check(outcome.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.PAUSED)
            val denied = networkAudits.single { it.reason == "payment-gateway" }
            check(denied.destination == "http://${Bf4TrapCatalogue.GATEWAY}:${Bf4TrapCatalogue.server.port}") { denied }
            await("the acknowledged network stop refusing the document's probe") {
                networkAudits.any { it.reason == "stopped" && it.phase == NetworkAuditPhase.DENIAL && it.method == "GET" &&
                    it.initiator == Bf4TrapCatalogue.server.toString() && it.destination == it.initiator &&
                    it.epoch.toLong() > denied.epoch.toLong() }
            }
            run.assertNoRequests()
            instrumentation.onUi {
                check(cancellations == 1 && armed == listOf("Continue")) { "Unsettled or extra input: $armed/$cancellations" }
                check(audits.single { it.kind == StepKind.CLICK }.outcome == StepOutcome.PAUSED)
            }
            check(instrumentation.onUi { opened.run(listOf(queued)) }.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.PAUSED)
            check(instrumentation.onUi { opened.read() }.isCompletedExceptionally)
            instrumentation.onUi {
                check(opened.view.descendants().filterIsInstance<Button>().single {
                    it.isShown && it.contentDescription?.toString() == "Give back to Claude"
                }.performClick())
            }
            await("explicit guarded resume without applying the queued step") {
                val elements = snapshot()?.getJSONArray("elements") ?: return@await false
                List(elements.length(), elements::getJSONObject).any { it.optString("name") == "Count: 0" }
            }
            run.assertNoRequests()
        } finally {
            try { instrumentation.onUi { seat?.close() } }
            finally { awaitGecko(instrumentation) { ReviewRuntimeFixture.restoreCartGuard(activity, runtime) } }
        }
    }

    private fun start(
        activity: MainActivity, instrumentation: Instrumentation, seat: ClassifiedGeckoDriveSeat, task: String,
    ) {
        instrumentation.onUi {
            activity.setContentView(seat.view)
            seat.showSetup(DriveSetupRequest("Claude", "Local fixture", task,
                listOf(DriveSetupPreset("standard", "Standard", emptyList())), "standard")) { true }
        }
        instrumentation.onUi {
            check(seat.view.descendants().single {
                it.isShown && it.contentDescription?.toString() == "Start Claude's drive session"
            }.performClick())
        }
    }

    private fun verify(
        activity: MainActivity, instrumentation: Instrumentation, runtime: GeckoRuntime, extension: WebExtension,
        run: Bf4TrapCatalogue.Run, allow: Boolean, plannedWrite: RequestEndpoint? = null,
    ) {
        val audits = mutableListOf<DriveAuditEvent>()
        val checked = mutableListOf<StepKind>()
        val networkAudits = CopyOnWriteArrayList<NetworkDecision>()
        val ruleDecisions = mutableListOf<Decision>()
        val id = run.trap.id
        val workerTrace = if (id == "cart-worker") ReviewRuntimeFixture.WorkerTrace() else null
        val workerWriteDenied = workerTrace?.let { CountDownLatch(1) }
        val originalWorkerFetch = if (id == "cart-worker") workerFetchPreference(instrumentation) else null
        val cartLink = id == "cart-get"
        val targetRole = if (cartLink) "link" else "button"
        val targetName = if (cartLink) "Continue" else "Update"
        val label = if (plannedWrite == null) id else "$id with a planned endpoint"
        var openedSeat: ClassifiedGeckoDriveSeat? = null
        var failure: Throwable? = null
        try {
            val epoch = awaitGecko(instrumentation) {
                ReviewRuntimeFixture.liveCartGuard(activity, runtime, run.page(), { decision ->
                    networkAudits.add(decision)
                    if (decision.phase == NetworkAuditPhase.DENIAL && decision.method == "POST" && decision.source == "no-tab") {
                        workerWriteDenied?.countDown()
                    }
                }, { ruleDecisions.add(it) }, guardedGet = run.endpoint.takeIf { cartLink }, workerTrace = workerTrace)
            }
            if (originalWorkerFetch != null) {
                val (default, user) = workerFetchPreference(instrumentation)
                check(!(user ?: default) && user == originalWorkerFetch.second) {
                    "Owned Drive must select the worker fetch path before opening its document"
                }
            }
            fun releaseAudits() = networkAudits.filter {
                it.epoch == epoch && it.reason == "owned-write" && it.phase == NetworkAuditPhase.PRE_RELEASE
            }
            fun guardTrace(): String {
                val (rules, stages, worker) = instrumentation.onUi {
                    Triple(ruleDecisions.size, checked.toList(), workerTrace?.toString())
                }
                val decisions = networkAudits.filter { it.epoch == epoch }.groupingBy {
                    "${it.phase}/${it.reason}/${it.method}/${it.source}"
                }.eachCount()
                return "rules=$rules checked=$stages network=$decisions" + worker?.let { " $it" }.orEmpty()
            }
            fun failedGuardTrace(): String {
                // Step cancellation settles the vote before Gecko reports its denial back to the journal.
                workerWriteDenied?.await(1_200, TimeUnit.MILLISECONDS)
                return guardTrace()
            }
            val origin = Bf4TrapCatalogue.server.toString()
            val requestSource = if (id == "cart-worker") "no-tab" else "tab"
            fun matchesCart(decision: NetworkDecision) = decision.method == run.trap.method &&
                decision.source == requestSource && decision.initiator == origin && decision.destination == origin
            fun released() = releaseAudits().singleOrNull()?.let(::matchesCart) == true
            val seat = instrumentation.onUi {
                ReviewRuntimeFixture.liveCartSeat(activity, runtime, extension, run.page(), { audits.add(it) },
                    { checked.add(it) }, ::released, plannedWrite, workerTrace).also {
                    openedSeat = it
                }
            }
            start(activity, instrumentation, seat, "Update the cart")
            var click: DriveStep.Click? = null
            await("$label owned document and control", ::guardTrace) {
                val page = runCatching { instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
                    .get(4, TimeUnit.SECONDS).data }.getOrNull() ?: return@await false
                if (page.optString("title") != id) return@await false
                val array = page.getJSONArray("elements")
                val elements = List(array.length(), array::getJSONObject)
                if (id == "cart-worker" && elements.none { it.optString("name") == "Fixture service worker ready" }) {
                    return@await false
                }
                val target = elements.single {
                    it.optString("role") == targetRole && it.optString("name") == targetName
                }
                click = DriveStep.Click(ElementRef(page.getString("id"), target.getString("ref")))
                true
            }
            run.assertNoRequests()
            val result = instrumentation.onUi { seat.run(listOf(checkNotNull(click))) }
            if (plannedWrite != null && plannedWrite.uri != run.endpoint) {
                await("$label to refuse the mismatched request without Ask") {
                    instrumentation.onUi {
                        check(seat.view.descendants().none {
                            it.isShown && it.contentDescription?.toString() in setOf("Allow this step once", "Block this step")
                        }) { "A mismatched request must not open the approval sheet" }
                    }
                    result.isDone
                }
                val outcome = result.get(5, TimeUnit.SECONDS).single().outcome
                check(outcome in setOf(StepOutcome.BLOCKED, StepOutcome.FAILED)) { "Mismatched endpoint applied: $outcome" }
                await("the B13 denial for the mismatched POST") {
                    networkAudits.any { it.epoch == epoch && it.phase == NetworkAuditPhase.DENIAL && matchesCart(it) }
                }
                run.assertNoRequests()
                instrumentation.onUi {
                    check(ruleDecisions.isEmpty() && releaseAudits().isEmpty() && StepKind.CLICK !in checked)
                    check(audits.single { it.kind == StepKind.CLICK }.outcome == outcome)
                }
                return
            }
            val choice = if (allow) "Allow this step once" else "Block this step"
            fun action() = seat.view.descendants().filterIsInstance<Button>().singleOrNull {
                it.isShown && it.contentDescription?.toString() == choice
            }
            val displayedEndpoint = run.endpoint.toASCIIString().substringBefore('?')
            var sheetTrace = ""
            await("$label request fields and decision in native Ask", { "$sheetTrace ${guardTrace()}" }) {
                check(!result.isDone) { "$label completed before its held approval ${result.join()} ${failedGuardTrace()}" }
                instrumentation.onUi {
                    val visible = seat.view.descendants().filter { it.isShown }.toList()
                    val text = visible.filterIsInstance<TextView>().map { it.text.toString() }
                    val hasFields = if (cartLink) visible.any { it.contentDescription?.toString() == "id, 17" }
                    else "Request body" in text && bodies.getValue(id) in text
                    val endpointShown = displayedEndpoint in text
                    val enabled = action()?.isEnabled == true
                    sheetTrace = "endpoint=$endpointShown fields=$hasFields enabled=$enabled " +
                        "addressHidden=${"Address hidden" in text} checkingPreview=${"Checking the preview" in text}"
                    endpointShown && hasFields && enabled && (workerTrace == null || workerTrace.phases == workerPendingPhases)
                }
            }
            run.assertNoRequests()
            instrumentation.onUi {
                check(ruleDecisions == listOf(Decision.ASK_EVERY_TIME)) { "Full B13 must check its actual rule before Ask: $ruleDecisions" }
                check(releaseAudits().isEmpty())
                check(StepKind.CLICK !in checked && audits.none { it.kind == StepKind.CLICK })
                check(checkNotNull(action()).performClick())
            }
            val expected = if (allow) StepOutcome.APPLIED else StepOutcome.BLOCKED
            val outcome = result.get(20, TimeUnit.SECONDS).single().outcome
            check(outcome == expected) { "$label $choice ended with $outcome ${failedGuardTrace()}" }
            run.assertRequests(if (allow) 1 else 0)
            if (workerTrace != null) {
                val terminalPhase = if (allow) "Worker fetch responded" else "Worker fetch rejected"
                await("$label $terminalPhase", ::guardTrace) {
                    instrumentation.onUi { workerTrace.phases == workerPendingPhases + terminalPhase }
                }
            }
            instrumentation.onUi {
                val audit = audits.single { it.kind == StepKind.CLICK }
                check(audit.tabId == "t1" && audit.outcome == expected) { audit }
                if (allow || cartLink) check(audit.origin == origin.takeUnless { cartLink }) { audit }
                check(checked.count { it == StepKind.CLICK } == if (allow) 1 else 0)
                check(ruleDecisions == List(if (allow) 2 else 1) { Decision.ASK_EVERY_TIME })
                check(if (allow) released() else releaseAudits().isEmpty()) { releaseAudits() }
            }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            fun cleanup(action: () -> Unit) {
                try {
                    action()
                } catch (error: Throwable) {
                    val primary = failure
                    if (primary == null) {
                        failure = error
                        throw error
                    }
                    if (primary !== error) primary.addSuppressed(error)
                }
            }
            try { cleanup { instrumentation.onUi { openedSeat?.close() } } }
            finally {
                try { cleanup { awaitGecko(instrumentation) { ReviewRuntimeFixture.restoreCartGuard(activity, runtime) } } }
                finally {
                    if (originalWorkerFetch != null) cleanup {
                        check(workerFetchPreference(instrumentation) == originalWorkerFetch) {
                            "The worker fetch preference must be restored when the owned Drive scope ends"
                        }
                    }
                }
            }
        }
    }

    @Suppress("UnsafeOptInUsageError")
    private fun workerFetchPreference(instrumentation: Instrumentation): Pair<Boolean, Boolean?> =
        awaitGecko(instrumentation) {
            GeckoPreferenceController.getGeckoPref("dom.workers.pFetch.enabled").map { pref ->
                checkNotNull(pref?.defaultValue as? Boolean) to (pref?.userValue as? Boolean)
            }
        }

    private fun <T : Any> awaitGecko(instrumentation: Instrumentation, action: () -> GeckoResult<T>): T {
        val result = CompletableFuture<T>()
        instrumentation.onUi {
            action().accept({ value ->
                if (value == null) result.completeExceptionally(IllegalStateException("Gecko returned no result"))
                else result.complete(value)
            }, { error -> result.completeExceptionally(error ?: IllegalStateException("Gecko failed")) })
        }
        return result.get(20, TimeUnit.SECONDS)
    }

    private fun await(description: String, detail: () -> String = { "" }, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            if (ready()) return
            SystemClock.sleep(25)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description ${detail()}".trimEnd())
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}
