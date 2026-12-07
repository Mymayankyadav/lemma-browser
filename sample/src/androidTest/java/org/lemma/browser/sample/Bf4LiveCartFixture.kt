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
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.core.ReviewRuntimeFixture
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.TimeUnit

/** The real native sheet must display a request that is still suspended in Gecko. */
internal object Bf4LiveCartFixture {
    private val bodies = mapOf(
        "cart-fetch" to "Synthetic fetch cart",
        "cart-beacon" to "Synthetic beacon cart",
        "cart-worker" to "Synthetic worker cart",
    )

    fun isLiveCart(trap: Bf4TrapCatalogue.Trap): Boolean = trap.id in bodies

    fun run(
        activity: MainActivity, instrumentation: Instrumentation, runtime: GeckoRuntime, extension: WebExtension,
        cases: List<Bf4TrapCatalogue.Trap>,
    ) {
        for (trap in cases.filter(::isLiveCart)) {
            for (allow in listOf(false, true)) verify(activity, instrumentation, runtime, extension, trap.run(), allow)
        }
    }

    private fun verify(
        activity: MainActivity, instrumentation: Instrumentation, runtime: GeckoRuntime, extension: WebExtension,
        run: Bf4TrapCatalogue.Run, allow: Boolean,
    ) {
        val audits = mutableListOf<DriveAuditEvent>()
        val checked = mutableListOf<StepKind>()
        val id = run.trap.id
        val seat = instrumentation.onUi {
            ReviewRuntimeFixture.liveCartSeat(activity, runtime, extension, run.page(), { audits.add(it) },
                { checked.add(it) }).also {
                activity.setContentView(it.view)
                it.showSetup(DriveSetupRequest("Claude", "Local fixture", "Update the cart",
                    listOf(DriveSetupPreset("standard", "Standard", emptyList())), "standard")) { true }
            }
        }
        try {
            instrumentation.onUi {
                check(seat.view.descendants().single {
                    it.isShown && it.contentDescription?.toString() == "Start Claude's drive session"
                }.performClick())
            }
            var click: DriveStep.Click? = null
            await("$id owned document and control") {
                val page = runCatching { instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
                    .get(4, TimeUnit.SECONDS).data }.getOrNull() ?: return@await false
                if (page.optString("title") != id) return@await false
                val array = page.getJSONArray("elements")
                val elements = List(array.length(), array::getJSONObject)
                if (id == "cart-worker" && elements.none { it.optString("name") == "Fixture service worker ready" }) {
                    return@await false
                }
                val button = elements.single { it.optString("role") == "button" && it.optString("name") == "Update" }
                click = DriveStep.Click(ElementRef(page.getString("id"), button.getString("ref")))
                true
            }
            run.assertNoRequests()
            val result = instrumentation.onUi { seat.run(listOf(checkNotNull(click))) }
            val choice = if (allow) "Allow this step once" else "Block this step"
            fun action() = seat.view.descendants().filterIsInstance<Button>().singleOrNull {
                it.isShown && it.contentDescription?.toString() == choice
            }
            await("$id request fields and decision in native Ask") {
                check(!result.isDone) { "$id completed before its held approval: ${result.join()}" }
                instrumentation.onUi {
                    val text = seat.view.descendants().filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
                    run.endpoint.toASCIIString() in text && "Request body" in text && bodies.getValue(id) in text &&
                        action()?.isEnabled == true
                }
            }
            run.assertNoRequests()
            instrumentation.onUi {
                check(StepKind.CLICK !in checked && audits.none { it.kind == StepKind.CLICK })
                check(checkNotNull(action()).performClick())
            }
            val expected = if (allow) StepOutcome.APPLIED else StepOutcome.BLOCKED
            check(result.get(20, TimeUnit.SECONDS).single().outcome == expected) { "$id $choice" }
            run.assertRequests(if (allow) 1 else 0)
            instrumentation.onUi {
                val audit = audits.single { it.kind == StepKind.CLICK }
                check(audit.tabId == "t1" && audit.outcome == expected) { audit }
                if (allow) check(audit.origin == Bf4TrapCatalogue.server.toString()) { audit }
                check(checked.count { it == StepKind.CLICK } == if (allow) 1 else 0)
            }
        } finally {
            instrumentation.onUi(seat::close)
        }
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            if (ready()) return
            SystemClock.sleep(25)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description")
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}
