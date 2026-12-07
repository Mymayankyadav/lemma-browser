// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Submitted field from the guard. The content script marks matches to discovered credentials. */
data class RequestField(
    val name: String,
    val value: String,
    val type: PreviewValueType = PreviewValueType.FORM,
    val knownCredential: Boolean = false,
)

internal class HeldRequest(
    val destination: URI,
    val displayAddress: URI?,
    val method: String,
    val fields: List<PreviewField>,
    val containsCredentials: Boolean,
    val sourceVisible: Boolean,
) {
    val decision = CompletableFuture<Boolean>()
}

/**
 * Holds one assembled browser request while the host's ordinary request rules stay active.
 * A browser adapter must await [hold]'s decision before releasing the original request.
 * When [settleCancellation] is enabled, cancellation must settle [delivery] with the
 * original request's confirmed receipt or a failed delivery.
 */
class RequestApprovalLease(
    private val context: StepContext,
    private val network: GuardLease,
    private val endpoint: RequestEndpoint? = null,
    private val dispatch: (() -> CompletionStage<Boolean>)? = null,
    private val delivery: CompletableFuture<Boolean> = CompletableFuture(),
    private val settleCancellation: Boolean = false,
    private val previewScreen: (() -> CompletionStage<Boolean>)? = null,
    private val captureLiveWrite: Boolean = false,
) : GuardLease {
    private val lock = Any()
    private var begun = false
    private var retired = false
    private var request: HeldRequest? = null
    private var releaseHidesSource = false
    private var previewCrop: String? = null
    internal val submission = CompletableFuture<HeldRequest?>()
    internal val transportClosed = CompletableFuture<Unit>()

    internal fun hasVisibleSource(): Boolean = synchronized(lock) { request?.sourceVisible == true && !releaseHidesSource }

    /** Bind the image after the browser adapter has verified its capture. */
    fun bindPreviewCrop(proof: String): Boolean = synchronized(lock) {
        if (!begun || retired || request != null || previewCrop != null || proof.isBlank()) return@synchronized false
        previewCrop = proof
        true
    }

    internal fun matchesPreviewCrop(proof: String): Boolean = synchronized(lock) { !retired && previewCrop == proof }

    internal fun hasPendingPreview(): Boolean = synchronized(lock) {
        val held = request
        !retired && previewCrop != null && held != null && !held.containsCredentials && !held.decision.isDone
    }

    /** A top-level GET can retire the page map while the original link's channel is still held. */
    internal fun screenedPendingGetAddress(candidate: HeldRequest): URI? {
        val expected = endpoint ?: return null
        val target = context.target ?: return null
        val source = context.displaySourceOrigin ?: return null
        val address = candidate.displayAddress ?: return null
        if (expected.method != "GET" || candidate.method != "GET" || candidate.destination != expected.uri ||
            target.role != "link" || context.destination != expected.uri || target.destination != expected.uri ||
            target.displaySourceOrigin != source || address.screenedDriveOrigin() != source ||
            address != target.displayAddress || address.rawQuery != null || address.rawFragment != null ||
            !candidate.sourceVisible || candidate.containsCredentials
        ) return null
        return synchronized(lock) {
            address.takeIf { !retired && request === candidate && !candidate.decision.isDone }
        }
    }

    internal fun screenPreview(): CompletionStage<Boolean> {
        if (!hasPendingPreview()) return blocked()
        return previewScreen?.invoke()?.handle { safe, error -> safe == true && error == null && hasPendingPreview() }
            ?: blocked()
    }

    /** Report the original document's source visibility before sending the permitted request. */
    fun recordReleaseSource(visible: Boolean): Boolean = synchronized(lock) {
        if (retired && visible || request?.decision?.getNow(false) != true) return@synchronized false
        releaseHidesSource = releaseHidesSource || !visible
        true
    }

    internal fun releaseWasAuthorized(): Boolean = synchronized(lock) { request?.decision?.getNow(false) == true }

    internal fun pendingCancellationReceipt(): CompletionStage<Boolean>? =
        delivery.takeIf { settleCancellation && releaseWasAuthorized() && !it.isDone }

    internal fun submissionDelivered(): Boolean = synchronized(lock) {
        val held = request ?: return@synchronized false
        // A policy-approved form can change server state through GET too. This
        // lease represents its exact held submission, never an ordinary read.
        held.decision.getNow(false) && runCatching { delivery.getNow(false) == true }.getOrDefault(false)
    }

    internal fun openDispatch(): CompletionStage<Boolean> = dispatch?.invoke() ?: CompletableFuture.completedFuture(true)

    internal fun begin(step: StepContext): Boolean = synchronized(lock) {
        if (begun || retired || context != step || context.target == null) return@synchronized false
        begun = true
        true
    }

    /**
     * Call at the blocking network boundary, using the owned session and request destination.
     * GET fields come from the actual query. Writes require all body fields, including repeats.
     * For a credential-bearing query, pass only its masked fields and omit the query from the URI.
     * Set sourceVisible only when the final field screening also confirms the source origin is public.
     * Incomplete or unsupported bodies must be passed as null. Await the result before sending.
     */
    fun hold(
        tabId: String,
        method: String,
        destination: URI,
        body: List<RequestField>? = null,
        maskedQuery: List<RequestField>? = null,
        displayAddress: URI? = null,
        sourceVisible: Boolean = false,
        cropProof: String? = null,
    ): CompletionStage<Boolean> {
        val target = context.target ?: return blocked()
        val planned = if (captureLiveWrite) context.page else endpoint?.uri ?: context.destination ?: return blocked()
        if (tabId != context.tabId || !destination.isWebUri() || destination.rawFragment != null ||
            destination.scheme != planned.scheme || !destination.host.equals(planned.host, ignoreCase = true) ||
            port(destination) != port(planned)
        ) return blocked()
        if (captureLiveWrite) {
            if (endpoint != null || target.formMethod != null || method !in capturedMethods) return blocked()
        } else {
            val expected = endpoint?.method ?: target.formMethod ?: return blocked()
            if (!method.equals(expected, ignoreCase = true) || path(destination) != path(planned) ||
                maskedQuery == null && (endpoint != null || method != "GET") && destination.rawQuery != planned.rawQuery
            ) return blocked()
        }
        if (maskedQuery != null && (destination.rawQuery != null || maskedQuery.none(RequestField::knownCredential) ||
                maskedQuery.any { it.type != PreviewValueType.FORM })
        ) return blocked()

        val query = maskedQuery ?: queryFields(destination.rawQuery) ?: return blocked()
        val fields = when (method) {
            "GET" -> query
            "POST", "PUT", "PATCH", "DELETE" -> body?.let { query + it }
            else -> null
        } ?: return blocked()
        if (fields.size > 40 || fields.any { !displayable(it.name, 160) || !displayable(it.value, 512) }) return blocked()

        val alreadyMasked = target.fields.filter(PreviewField::masked).map(PreviewField::name).toSet()
        var containsCredentials = false
        val preview = fields.map { field ->
            val words = field.name.replace(acronymBoundary, "$1 $2")
                .replace(camelBoundary, "$1 $2").replace(fieldSeparator, " ")
            val privateName = field.name.containsCardNumber()
            val credential = privateName || field.knownCredential || credentialField.containsMatchIn(words) ||
                field.value.containsCardNumber()
            containsCredentials = containsCredentials || credential
            val masked = credential || field.name in alreadyMasked || privateField.containsMatchIn(words)
            PreviewField(if (privateName) MASK else field.name, if (masked) MASK else field.value, masked, field.type)
        }
        val candidate = HeldRequest(destination, displayAddress, method, preview, containsCredentials, sourceVisible)
        synchronized(lock) {
            if (!begun || retired || request != null || previewCrop != cropProof) return blocked()
            request = candidate
        }
        submission.complete(candidate)
        return candidate.decision.thenApply { it }
    }

    /** Release only the same suspended request from which the owner saw the preview. */
    internal fun release(candidate: HeldRequest): Boolean {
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
        try {
            network.cancel()
        } finally {
            submission.complete(null)
        }
    }

    private fun queryFields(raw: String?): List<RequestField>? {
        if (raw.isNullOrEmpty()) return emptyList()
        if (raw.length > 32_768) return null
        return try {
            raw.split('&').filter(String::isNotEmpty).map { field ->
                val pair = field.split('=', limit = 2)
                RequestField(URLDecoder.decode(pair.first(), "UTF-8"),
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
        const val MASK = "••••"
        val capturedMethods = setOf("POST", "PUT", "PATCH")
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
    }
}
