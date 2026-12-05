// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Submitted names and values from the guard's fully decoded HTTP request body. */
data class FormRequestField(val name: String, val value: String)

internal class HeldForm(
    val destination: URI,
    val fields: List<PreviewField>,
    val containsCredentials: Boolean,
) {
    val decision = CompletableFuture<Boolean>()
}

/**
 * The network guard returns this lease for a form target and holds the original request by
 * awaiting [hold]'s decision. It keeps the ordinary request rules active and does not forward
 * additional or unmatched form requests. A plain lease cannot authorize a form tap.
 */
class FormRequestLease(private val context: StepContext, private val network: GuardLease) : GuardLease {
    private val lock = Any()
    private var begun = false
    private var retired = false
    private var request: HeldForm? = null
    internal val submission = CompletableFuture<HeldForm?>()

    internal fun begin(step: StepContext): Boolean = synchronized(lock) {
        if (begun || retired || context != step || context.target?.formMethod == null) return@synchronized false
        begun = true
        true
    }

    /**
     * Call at the blocking network boundary, using the owned session and request destination.
     * GET fields come from the actual query. POST requires the complete body fields, including repeats.
     * Incomplete or unsupported bodies must be passed as null. Await the result before sending.
     */
    fun hold(
        tabId: String,
        method: String,
        destination: URI,
        body: List<FormRequestField>? = null,
    ): CompletionStage<Boolean> {
        val target = context.target ?: return blocked()
        val planned = context.destination ?: return blocked()
        if (tabId != context.tabId || !method.equals(target.formMethod, ignoreCase = true) ||
            !destination.isWebUri() || destination.rawFragment != null ||
            destination.scheme != planned.scheme || !destination.host.equals(planned.host, ignoreCase = true) ||
            port(destination) != port(planned) || path(destination) != path(planned)
        ) return blocked()

        val fields = when (method) {
            "GET" -> queryFields(destination.rawQuery)
            "POST" -> if (destination.rawQuery == planned.rawQuery) body else null
            else -> null
        } ?: return blocked()
        if (fields.size > 40 || fields.any { !displayable(it.name, 160) || !displayable(it.value, 512) }) return blocked()

        val alreadyMasked = target.fields.filter(PreviewField::masked).map(PreviewField::name).toSet()
        var containsCredentials = false
        val preview = fields.map { field ->
            val words = field.name.replace(acronymBoundary, "$1 $2")
                .replace(camelBoundary, "$1 $2").replace(fieldSeparator, " ")
            val credential = credentialField.containsMatchIn(words) || cardNumber.containsMatchIn(field.value)
            containsCredentials = containsCredentials || credential
            val masked = credential || field.name in alreadyMasked || privateField.containsMatchIn(words)
            PreviewField(field.name, if (masked) "••••" else field.value, masked)
        }
        val candidate = HeldForm(destination, preview, containsCredentials)
        synchronized(lock) {
            if (!begun || retired || request != null) return blocked()
            request = candidate
        }
        submission.complete(candidate)
        return candidate.decision.thenApply { it }
    }

    /** Release only the same suspended request from which the owner saw the preview. */
    internal fun release(candidate: HeldForm): Boolean {
        val matched = synchronized(lock) { !retired && request === candidate && !candidate.containsCredentials }
        return matched && candidate.decision.complete(true)
    }

    override fun finish(): CompletionStage<Boolean> = network.finish()

    override fun cancel() {
        val pending = synchronized(lock) {
            if (retired) return
            retired = true
            request
        }
        pending?.decision?.complete(false)
        submission.complete(null)
        network.cancel()
    }

    private fun queryFields(raw: String?): List<FormRequestField>? {
        if (raw.isNullOrEmpty()) return emptyList()
        if (raw.length > 32_768) return null
        return try {
            raw.split('&').filter(String::isNotEmpty).map { field ->
                val pair = field.split('=', limit = 2)
                FormRequestField(URLDecoder.decode(pair.first(), "UTF-8"),
                    URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8"))
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun displayable(value: String, limit: Int): Boolean = value.length <= limit &&
        value.none { it.isISOControl() || it == '\uFFFD' || Character.getType(it) == Character.FORMAT.toInt() }

    private fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
    private fun path(uri: URI) = uri.rawPath.ifEmpty { "/" }
    private fun blocked() = CompletableFuture.completedFuture(false)

    private companion object {
        val acronymBoundary = Regex("([A-Z])([A-Z][a-z])")
        val camelBoundary = Regex("([a-z0-9])([A-Z])")
        val fieldSeparator = Regex("[^A-Za-z0-9]+")
        // Keep credential names aligned with page-map privacy.js, with anti-CSRF fields masked below.
        val credentialField = Regex(
            "(?i)\\b(?:pass(?:word|wd|phrase|code|key)|otp|pin|cv[cvn]|cid|pan|" +
                "(?:one ?time|verification|2fa|mfa|security|access|auth(?:entication)?|confirmation) ?(?:code|number|token|pin)|" +
                "(?:cc|credit|debit|payment|card) ?(?:num(?:ber)?|no|expiry|expiration|code|holder|cvc|cvv|month|year)|" +
                "credit ?card|debit ?card|user ?name|login|secret|api ?key|private ?key|upi ?(?:id|pin))\\b",
        )
        val privateField = Regex("(?i)csrf|xsrf|nonce|token|authenticity")
        val cardNumber = Regex("(?<![0-9])(?:[0-9][ -]?){12,18}[0-9](?![ -]?[0-9])")
    }
}
