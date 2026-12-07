// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.payment

import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.lemma.browser.agent.ApprovalChoice
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.RequestApprovalLease
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect

object PaymentLinksCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val upi = "upi://pay?pa=demo%40fixture.invalid&am=24.50"
        val wrapper = "intent://pay?pa=demo%40fixture.invalid&am=24.50#Intent;scheme=upi;" +
            "action=android.intent.action.SEND;package=fixture.handler;component=fixture/.Handler;" +
            "S.browser_fallback_url=https%3A%2F%2Ffixture.invalid;end"
        check(PaymentLink.appData(wrapper) == URI(upi))
        check(PaymentLink.appData(upi) == URI(upi))
        check(PaymentLink.appData(upi.replace("upi:", "UPI:")) == URI(upi))
        check(PaymentLink.appData("tez://upi/pay?am=24.50") == URI("tez://upi/pay?am=24.50"))
        for (invalid in listOf(
            "intent://pay?pa=x#Intent;scheme=https;end",
            "intent://pay?pa=x#Intent;scheme=upi;scheme=https;end",
            "upi://fixture.invalid/pay?pa=x",
            "upi://owner@pay?pa=x",
            "upi://pay?pa=x#fragment",
            "upi://pay:123?pa=x",
            "upi://pay",
        )) check(PaymentLink.appData(invalid) == null) { "Unsafe payment data admitted" }

        for (step in listOf(DriveStep.Navigate(URI(wrapper)), DriveStep.OpenTab(URI(upi)))) {
            val refused = PaymentLink.forRunner(step)
            check(refused.kind in setOf(StepKind.NAVIGATE, StepKind.TAB_OPEN) && refused.kind == step.kind)
            check(PaymentLink.refusedByRunner(refused) && !PaymentLink.refusedByRunner(step))
        }
        check(!PaymentLink.refusedByRunner(DriveStep.Navigate(URI("https://payment-handover.invalid/"))))
        check(PaymentPrompt.visibleAmount("₹2,349") != null)
        check(PaymentPrompt.visibleAmount("₹20.5") == "₹20.5")
        check(PaymentPrompt.visibleAmount("Rs. 1499") != null)
        check(PaymentPrompt.visibleAmount("PrivateApp ₹2,349") == null)
        check(PaymentPrompt.amountKey("₹2,349.00") == PaymentPrompt.amountKey("INR 2349"))
        check(PaymentPrompt.amountKey("Rs. 2349") != PaymentPrompt.amountKey("USD 2349"))
        checkoutProvenance()
        earlyGatewayDenials()
        auditBeforeHandover()
        println("B24 payment links, display values, checkout provenance, gateway ordering and handover audit checks passed")
    }

    private fun auditBeforeHandover() {
        for (scenario in listOf("pause", "audit-failure", "stop")) {
            val page = URI("https://merchant.fixture.invalid/")
            val destination = page.resolve("search")
            val click = DriveStep.Click(ElementRef("12345:1", "e1"))
            val target = StepTarget(click.target, "button", "Search", "submit", false, destination,
                "post", emptyList(), true, TargetRect(0f, 0f, 40f, 40f))
            val stepContext = StepContext(click, "t1", page, destination, target)
            val browser = object : DriveBrowser {
                override fun isAvailable() = true
                override fun tabs() = listOf(DriveTab("t1", "", false, true))
                override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
                    CompletableFuture.completedFuture(object : PreparedBrowserStep {
                        override val context = stepContext
                        override fun screenPresentation() = CompletableFuture.completedFuture(true)
                    })
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean) =
                    CompletableFuture.completedFuture(stillAuthorized())
                override fun cancelInput() = Unit
            }
            var time = 0L
            val scheduler = object : DriveScheduler {
                override fun nowMillis() = time
                override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
                override fun dispatch(action: () -> Unit) = action()
            }
            val receipt = CompletableFuture<Boolean>()
            val network = object : GuardLease {
                override fun finish() = receipt
                override fun cancel() = Unit
            }
            val lease = RequestApprovalLease(stepContext, network, delivery = receipt, settleCancellation = true)
            val events = mutableListOf<String>()
            val runner = StepRunner(browser, { StepPermission.Ask() }, { CompletableFuture.completedFuture(lease) }, {
                check(scenario != "audit-failure") { "Synthetic audit failure" }
                events.add("audit")
            }, scheduler)
            val audit = PaymentStepAudit()
            check(runner.giveBack())
            val batch = audit.track { runner.run(listOf(click)) }
            val held = lease.hold("t1", "POST", destination, listOf(RequestField("query", "fixture")))
            time += StepRunner.APPROVAL_TAP_GUARD_MS
            check(runner.decide(checkNotNull(runner.state.approval).id, ApprovalChoice.ALLOW_ONCE))
            check(held.toCompletableFuture().getNow(false))

            val notice = PaymentNotice(audit.settled, PaymentHandover { events.add(it.wireValue) })
            runner.pause(PauseReason.TAKE_OVER)
            notice.publish({ runner.state.mode == DriveMode.YOU_ARE_DRIVING }) { }
            check(events.isEmpty() && !notice.published && !batch.isDone)
            check(audit.track<Unit> { error("Must keep the existing audit fence") }.isCompletedExceptionally)
            if (scenario == "stop") {
                notice.resolve(PaymentStatus.CANCELLED)
                runner.stop()
                check(events.isEmpty())
            }
            receipt.complete(false)
            when (scenario) {
                "audit-failure" -> check(batch.isCompletedExceptionally && events.isEmpty() && !notice.published)
                "stop" -> check(events == listOf("audit", "you cancelled") && !notice.published)
                else -> check(events == listOf("audit", "your_turn_payment") && notice.published)
            }
        }
    }

    private fun earlyGatewayDenials() {
        val waiting = PendingGatewayNotices()
        for (tab in 1..32) check(waiting.remember(tab))
        check(waiting.remember(7))
        check(!waiting.remember(33))
        check(!waiting.take(33))
        check(waiting.take(7) && !waiting.take(7))
        check(waiting.remember(33) && waiting.take(33))
        waiting.clear()
        check(!waiting.take(8))
    }

    private fun checkoutProvenance() {
        val provenance = PaymentProvenance()
        val tab = PaymentProvenance.Tab()
        val checkout = URI("https://store.fixture.invalid/checkout")
        val lateReceipt = URI("https://return.fixture.invalid/thanks?receipt=fixture")
        val unrelated = URI("https://catalogue.fixture.invalid/books")
        provenance.protect(tab, checkout)
        // After Give back, a page-driven return does not grant a new read capability.
        provenance.visit(tab, lateReceipt)
        check(provenance.restricted(tab, lateReceipt))
        check(provenance.restricted(PaymentProvenance.Tab(), lateReceipt))
        provenance.beginDeparture(tab, lateReceipt)
        provenance.visit(tab, lateReceipt)
        provenance.finishDeparture(tab, lateReceipt, applied = true)
        check(provenance.restricted(tab, lateReceipt))
        provenance.beginDeparture(tab, unrelated)
        provenance.visit(tab, unrelated)
        check(provenance.restricted(tab, unrelated))
        provenance.finishDeparture(tab, unrelated, applied = true)
        check(!provenance.restricted(tab, unrelated))
        provenance.visit(tab, checkout)
        check(provenance.restricted(tab, checkout))
    }
}
