// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.payment

import java.net.URI
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.StepKind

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
        println("B24 payment links, display values, checkout provenance and gateway ordering checks passed")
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
