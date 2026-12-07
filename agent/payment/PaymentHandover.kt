// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.payment

import java.net.URI
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.lemma.browser.agent.DriveStep

/** The only payment messages a Drive host forwards to the chat. */
enum class PaymentStatus(val wireValue: String) {
    YOUR_TURN("your_turn_payment"),
    FINISHED("you finished"),
    CANCELLED("you cancelled"),
}

/** Enable on the host's beta Drive seat and forward only [PaymentStatus.wireValue]. */
fun interface PaymentHandover {
    fun onStatus(status: PaymentStatus)
}

/** The runner publishes its batch result only after the step audit has settled. */
internal class PaymentStepAudit {
    private var pending: CompletableFuture<Unit>? = null
    val settled: CompletionStage<Unit> get() = pending ?: CompletableFuture.completedFuture(Unit)

    fun <T> track(start: () -> CompletableFuture<T>): CompletableFuture<T> {
        if (pending != null) return CompletableFuture<T>().apply {
            completeExceptionally(IllegalStateException("A drive batch is already active"))
        }
        val audit = CompletableFuture<Unit>()
        pending = audit
        val batch = try {
            start()
        } catch (failure: RuntimeException) {
            pending = null
            audit.completeExceptionally(failure)
            throw failure
        }
        return batch.whenComplete { _, failure ->
            pending = null
            if (failure == null) audit.complete(Unit) else audit.completeExceptionally(failure)
        }
    }
}

/** One owner handover. The UI and the runner use this on the same thread. */
internal class PaymentNotice(private val audited: CompletionStage<Unit>, private val handover: PaymentHandover) {
    var published = false
        private set

    fun publish(current: () -> Boolean, onPublished: () -> Unit) {
        audited.thenRun {
            if (current()) {
                published = true
                onPublished()
                if (current()) handover.onStatus(PaymentStatus.YOUR_TURN)
            }
        }
    }

    fun resolve(choice: PaymentStatus) {
        audited.thenRun { handover.onStatus(choice) }
    }
}

/** Native chrome only. This object never enters a page map, tool result, or audit. */
internal data class PaymentPrompt(val site: String, val amount: String?, val canRetry: Boolean = false) {
    val text: String get() = "Your turn: pay" + (amount?.let { " $it" } ?: "") + " on $site in your UPI app"

    companion object {
        private val currency = Regex("""(₹|INR |USD |EUR |GBP |Rs\. |[$€£])([0-9]{1,10}|[0-9]{1,3}(?:,[0-9]{2,3}){1,4})(?:\.([0-9]{1,2}))?""")
        fun visibleAmount(value: String?) = value?.takeIf { it.length <= 24 && currency.matches(it) }

        fun amountKey(value: String): String {
            val (prefix, whole, fraction) = currency.matchEntire(value)?.destructured ?: return value
            val unit = when (val symbol = prefix.trim()) {
                "₹", "Rs." -> "INR"
                else -> symbol
            }
            val digits = whole.replace(",", "").trimStart('0').ifEmpty { "0" }
            return unit + digits + "." + fraction.padEnd(2, '0')
        }
    }
}

internal object PaymentLink {
    private val paymentSchemes = setOf("upi", "tez", "gpay", "phonepe", "paytmmp", "bhim")
    private val refused = URI("https://payment-handover.invalid/")

    /**
     * StepRunner accepts only web URLs. Substitute an in-process marker so it can audit
     * and refuse this step in its normal batch order. The marker never reaches Gecko.
     */
    fun forRunner(step: DriveStep): DriveStep = when (step) {
        is DriveStep.Navigate -> if (isPayment(step.uri.toString())) DriveStep.Navigate(refused) else step
        is DriveStep.OpenTab -> if (isPayment(step.uri.toString())) DriveStep.OpenTab(refused) else step
        else -> step
    }

    fun refusedByRunner(step: DriveStep): Boolean = when (step) {
        is DriveStep.Navigate -> step.uri === refused
        is DriveStep.OpenTab -> step.uri === refused
        else -> false
    }

    fun isPayment(raw: String): Boolean {
        val scheme = raw.substringBefore(':', "").lowercase(Locale.ROOT)
        if (scheme in paymentSchemes) return true
        return scheme == "intent" && intentScheme(raw) in paymentSchemes
    }

    /** Build fresh ACTION_VIEW data. Site-supplied Android intent metadata has no authority. */
    fun appData(raw: String): URI? {
        if (raw.length !in 1..4096 || raw.any { it !in '!'..'~' || it == '\\' }) return null
        val data = if (raw.startsWith("intent:", ignoreCase = true)) {
            val scheme = intentScheme(raw)?.takeIf { it in paymentSchemes } ?: return null
            "$scheme:" + raw.substringAfter(':').substringBefore("#Intent;")
        } else raw
        val uri = runCatching { URI(data) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in paymentSchemes || uri.rawFragment != null || uri.rawUserInfo != null || uri.port != -1) return null
        val endpoint = when (uri.host?.lowercase(Locale.ROOT)) {
            "upi" -> uri.path.removePrefix("/")
            "pay", "collect" -> uri.host.lowercase(Locale.ROOT).takeIf { uri.path.isEmpty() || uri.path == "/" }
            else -> null
        }
        return if (endpoint in setOf("pay", "collect") && !uri.rawQuery.isNullOrBlank()) {
            URI("$scheme:" + uri.rawSchemeSpecificPart)
        } else null
    }

    private fun intentScheme(raw: String): String? {
        val fields = raw.substringAfter("#Intent;", "").takeIf { it.endsWith(";end") } ?: return null
        return fields.split(';').mapNotNull { it.takeIf { item -> item.startsWith("scheme=") }?.substringAfter('=') }
            .singleOrNull()?.lowercase(Locale.ROOT)
    }
}
