// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.agent.approval.ApprovalSummary
import org.lemma.browser.agent.approval.canonicalJson
import org.lemma.browser.rules.PasskeyRequirement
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

/**
 * Exact request metadata supplied by the trusted host before presenting a passkey sheet.
 * Body fields use the guard's ordered form or flat JSON representation, including repeats.
 * GET carries its submitted fields in [destination]'s exact query.
 */
class ApprovalRequest(val method: String, val destination: URI, body: List<RequestField> = emptyList()) {
    private val fields = body.toList()

    internal fun commit(binder: ApprovalRequestCommitment.Binder, nativeForm: Boolean): ApprovalRequestCommitment? {
        if (method !in approvalMethods || !destination.isWebUri() || destination.scheme != "https" ||
            destination.rawFragment != null || method == "GET" && fields.isNotEmpty() ||
            method != "GET" && fields.isEmpty()
        ) return null
        if (nativeForm && method != "GET" && !preservesFormOrder(fields)) return null
        if (!nativeForm && (fields.any { it.type == PreviewValueType.FORM } ||
                fields.map(RequestField::name).distinct().size != fields.size)
        ) return null
        val query = queryFields(destination.rawQuery) ?: return null
        val all = query + fields
        if (!displayableFields(all) || all.any(RequestField::containsCredential)) return null
        return commitRequest(binder, method, destination, fields)
    }
}

internal class HeldRequest(
    val destination: URI,
    val displayAddress: URI?,
    val method: String,
    val fields: List<PreviewField>,
    val containsCredentials: Boolean,
    val sourceVisible: Boolean,
    val approvalCommitment: ApprovalRequestCommitment? = null,
) {
    val decision = CompletableFuture<Boolean>()
}

/**
 * Holds one assembled browser request while the host's ordinary request rules stay active.
 * A browser adapter awaits [hold]'s decision before releasing the original request. When it
 * requires final release screening, a signed request also needs [authorizeScreenedRelease].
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
    private class PendingRelease(
        val proof: ApprovalAuthority.DispatchProof,
        val summary: ApprovalSummary,
        val currentRequirement: () -> PasskeyRequirement?,
    ) {
        var verifying = false
    }

    private val lock = Any()
    private var begun = false
    private var retired = false
    private var request: HeldRequest? = null
    private var approvalBinder: ApprovalRequestCommitment.Binder? = null
    private var releaseHidesSource = false
    private var pendingPostSource: String? = null
    private var previewCrop: String? = null
    private var releaseRequestId: String? = null
    private var pendingRelease: PendingRelease? = null
    private var releaseGranted = false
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

    /** Gecko retires the page map when the native form's top-level load starts. */
    internal fun sourceNavigationStarted(url: String, visibleOrigin: String?) = synchronized(lock) {
        val expected = endpoint
        pendingPostSource = visibleOrigin?.takeIf { source ->
            begun && !retired && approvalBinder != null && previewCrop != null &&
                expected?.method == "POST" && context.target?.formMethod.equals("post", ignoreCase = true) &&
                expected.uri.toASCIIString() == url.substringBefore('#') &&
                source == context.displaySourceOrigin && source == context.target?.displaySourceOrigin &&
                source == context.page.screenedDriveOrigin() && source == expected.uri.screenedDriveOrigin()
        }
    }

    /** Only the screened, signed hold can confirm the original source once that map is gone. */
    internal fun screenedPendingPostSource(candidate: HeldRequest): String? = synchronized(lock) {
        pendingPostSource?.takeIf {
            requiresReleaseGrant() && matchesRequest(candidate) && candidate.approvalCommitment != null &&
                candidate.method == "POST" && candidate.destination.toASCIIString() == endpoint?.uri?.toASCIIString() &&
                candidate.sourceVisible && !releaseHidesSource && (!candidate.decision.isDone || pendingRelease != null)
        }
    }

    /** A top-level GET can retire the page map while the original link's channel is still held. */
    internal fun screenedPendingGetAddress(candidate: HeldRequest): URI? {
        val expected = endpoint ?: return null
        val target = context.target ?: return null
        val source = context.displaySourceOrigin ?: return null
        val address = candidate.displayAddress ?: return null
        val exactDestination = expected.uri.toASCIIString()
        val displayAddress = address.toASCIIString()
        if (!expected.matchesGetLink(context) || candidate.method != "GET" ||
            candidate.destination.toASCIIString() != exactDestination ||
            target.displaySourceOrigin != source || context.page.screenedDriveOrigin() != source ||
            address.screenedDriveOrigin() != source || displayAddress != target.displayAddress?.toASCIIString() ||
            displayAddress != exactDestination.substringBefore('?').take(240) ||
            address.rawQuery != null || address.rawFragment != null ||
            !candidate.sourceVisible || candidate.containsCredentials
        ) return null
        return synchronized(lock) {
            address.takeIf { !retired && request === candidate && previewCrop != null && !candidate.decision.isDone }
        }
    }

    internal fun screenPreview(): CompletionStage<Boolean> {
        if (!hasPendingPreview()) return blocked()
        return previewScreen?.invoke()?.handle { safe, error -> safe == true && error == null && hasPendingPreview() }
            ?: blocked()
    }

    /** Bind the Gecko request before handing its assembled request to [hold]. */
    internal fun bindReleaseScreening(requestId: String): Boolean = synchronized(lock) {
        if (!begun || retired || request != null || releaseRequestId != null) return@synchronized false
        releaseRequestId = requestId
        true
    }

    private fun requiresReleaseGrant() = releaseRequestId != null && approvalBinder != null

    internal fun needsReleaseConfirmation(): Boolean = synchronized(lock) { requiresReleaseGrant() }

    /** Start the separate network audit while retaining the one-use signed continuation. */
    internal fun recordPreAuditScreening(requestId: String, visible: Boolean, cropProof: String): Boolean = synchronized(lock) {
        if (retired || releaseRequestId != requestId || previewCrop != cropProof ||
            request?.decision?.getNow(false) != true || requiresReleaseGrant() && pendingRelease == null
        ) return@synchronized false
        releaseHidesSource = releaseHidesSource || !visible
        true
    }

    /** Recheck the signed approval after screening and authorize this held request once. */
    internal fun authorizeScreenedRelease(
        requestId: String,
        visible: Boolean,
        cropProof: String,
    ): ApprovalAuthority.ReleaseAuthorization? {
        val pending = synchronized(lock) {
            if (retired || releaseRequestId != requestId || previewCrop != cropProof) return null
            val release = pendingRelease ?: return null
            if (release.verifying) return null
            release.verifying = true
            releaseHidesSource = releaseHidesSource || !visible
            release
        }
        val authorization = pending.proof.verifyForRelease(pending.summary, pending.currentRequirement)
        return synchronized(lock) {
            if (pendingRelease !== pending) return@synchronized null
            pendingRelease = null
            if (authorization == null) return@synchronized null
            releaseGranted = true
            authorization
        }
    }

    /** Report the original document's source visibility before sending the permitted request. */
    fun recordReleaseSource(visible: Boolean): Boolean = synchronized(lock) {
        if (retired && visible || !hasReleaseAuthorization()) return@synchronized false
        releaseHidesSource = releaseHidesSource || !visible
        true
    }

    private fun hasReleaseAuthorization() = request?.decision?.getNow(false) == true &&
        (!requiresReleaseGrant() || releaseGranted)

    internal fun releaseWasAuthorized(): Boolean = synchronized(lock) { hasReleaseAuthorization() }

    internal fun pendingCancellationReceipt(): CompletionStage<Boolean>? =
        delivery.takeIf { settleCancellation && releaseWasAuthorized() && !it.isDone }

    internal fun submissionDelivered(): Boolean = synchronized(lock) {
        // A policy-approved form can change server state through GET too. This
        // lease represents its exact held submission, never an ordinary read.
        hasReleaseAuthorization() && runCatching { delivery.getNow(false) == true }.getOrDefault(false)
    }

    internal fun openDispatch(): CompletionStage<Boolean> = dispatch?.invoke() ?: CompletableFuture.completedFuture(true)

    internal fun begin(step: StepContext, binder: ApprovalRequestCommitment.Binder? = null): Boolean = synchronized(lock) {
        if (begun || retired || context != step || context.target == null) return@synchronized false
        if (binder?.bindLease() == false) return@synchronized false
        approvalBinder = binder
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
        if (endpoint?.method == "GET" && !body.isNullOrEmpty()) return blocked()
        if (maskedQuery != null && (destination.rawQuery != null || maskedQuery.none(RequestField::knownCredential) ||
                maskedQuery.any { it.type != PreviewValueType.FORM })
        ) return blocked()

        val binder = synchronized(lock) {
            if (!begun || retired || request != null || previewCrop != cropProof) return blocked()
            approvalBinder
        }
        val query = maskedQuery ?: queryFields(destination.rawQuery) ?: return blocked()
        val bodyFields = body?.toList()
        val fields = when (method) {
            "GET" -> query
            "POST", "PUT", "PATCH", "DELETE" -> bodyFields?.let { query + it }
            else -> null
        } ?: return blocked()
        if (!displayableFields(fields)) return blocked()

        val credentials = fields.map(RequestField::containsCredential)
        val containsCredentials = credentials.any { it }
        // Upstream may already have screened credentials. Commit eligible transport data before
        // masking private preview fields, and keep only the digest alongside the held request.
        val commitment = binder?.takeIf { !containsCredentials && maskedQuery == null &&
            (method == "GET" || target.formMethod == null || preservesFormOrder(checkNotNull(bodyFields))) }?.let {
            commitRequest(it, method, destination, if (method == "GET") emptyList() else checkNotNull(bodyFields))
        }

        val alreadyMasked = target.fields.filter(PreviewField::masked).map(PreviewField::name).toSet()
        val preview = fields.mapIndexed { index, field ->
            val privateName = field.name.containsCardNumber()
            val masked = credentials[index] || field.name in alreadyMasked || privateField.containsMatchIn(field.words())
            PreviewField(if (privateName) MASK else field.name, if (masked) MASK else field.value, masked, field.type)
        }
        val candidate = HeldRequest(destination, displayAddress, method, preview, containsCredentials, sourceVisible, commitment)
        synchronized(lock) {
            if (!begun || retired || request != null || previewCrop != cropProof) return blocked()
            request = candidate
        }
        submission.complete(candidate)
        return candidate.decision.thenApply { it }
    }

    /** Release only the same suspended request from which the owner saw the preview. */
    internal fun release(candidate: HeldRequest): Boolean {
        val matched = synchronized(lock) { approvalBinder == null && canRelease(candidate) }
        return matched && candidate.decision.complete(true)
    }

    internal fun approvalCommitment(candidate: HeldRequest): ApprovalRequestCommitment? = synchronized(lock) {
        candidate.approvalCommitment.takeIf { approvalBinder != null && matchesRequest(candidate) &&
            (!candidate.decision.isDone || pendingRelease != null) }
    }

    internal fun release(
        candidate: HeldRequest,
        proof: ApprovalAuthority.DispatchProof,
        current: ApprovalSummary,
        currentRequirement: () -> PasskeyRequirement?,
    ): Boolean {
        val commitment = approvalCommitment(candidate) ?: return false
        if (commitment != current.requestCommitment) return false
        if (needsReleaseConfirmation()) {
            if (!proof.isCurrent(current, currentRequirement)) return false
            return synchronized(lock) {
                if (!canRelease(candidate)) return@synchronized false
                pendingRelease = PendingRelease(proof, current, currentRequirement)
                candidate.decision.complete(true)
            }
        }
        if (proof.verifyForRelease(current, currentRequirement) == null) return false
        return synchronized(lock) { canRelease(candidate) && candidate.decision.complete(true) }
    }

    private fun matchesRequest(candidate: HeldRequest) = !retired && request === candidate && !candidate.containsCredentials

    private fun canRelease(candidate: HeldRequest) = matchesRequest(candidate) && !candidate.decision.isDone

    override fun finish(): CompletionStage<Boolean> = network.finish()

    override fun cancel() {
        val (held, proof) = synchronized(lock) {
            if (retired) return
            retired = true
            val proof = pendingRelease?.proof
            pendingRelease = null
            request to proof
        }
        proof?.discard()
        held?.decision?.complete(false)
        try {
            network.cancel()
        } finally {
            submission.complete(null)
        }
    }

    private fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
    private fun path(uri: URI) = uri.rawPath.ifEmpty { "/" }
    private fun blocked() = CompletableFuture.completedFuture(false)
}

/** Gecko's formData groups repeated names and JavaScript sorts array-index keys. */
private fun preservesFormOrder(fields: List<RequestField>): Boolean {
    if (fields.any { it.type != PreviewValueType.FORM }) return false
    val names = fields.map(RequestField::name)
    if (names.distinct().size <= 1) return true
    if (names.distinct().size != names.size) return false
    return names.none { name ->
        val index = name.toLongOrNull()
        index != null && index in 0L until 4_294_967_295L && name == index.toString()
    }
}

private fun commitRequest(
    binder: ApprovalRequestCommitment.Binder,
    method: String,
    destination: URI,
    body: List<RequestField>,
): ApprovalRequestCommitment? {
    if (body.any { !it.name.isUnicodeScalarString() || !it.value.isUnicodeScalarString() }) return null
    val request = mapOf(
        "body" to body.map { listOf(it.name, it.type.wireName, it.value) },
        "method" to method,
        "url" to destination.toASCIIString(),
    )
    val origin = destination.httpsDriveOrigin() ?: return null
    return binder.commit(canonicalJson(request).toByteArray(Charsets.UTF_8), origin)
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

private fun String.isUnicodeScalarString(): Boolean =
    codePoints().noneMatch { Character.getType(it) == Character.SURROGATE.toInt() }

private fun displayableFields(fields: List<RequestField>): Boolean =
    fields.size <= 40 && fields.all { displayable(it.name, 160) && displayable(it.value, 512) }

private fun displayable(value: String, limit: Int): Boolean = value.length <= limit &&
    value.none { it.isISOControl() || it == '\uFFFD' || Character.getType(it) == Character.FORMAT.toInt() }

private fun RequestField.words(): String = name.replace(acronymBoundary, "$1 $2")
    .replace(camelBoundary, "$1 $2").replace(fieldSeparator, " ")

private fun RequestField.containsCredential(): Boolean = name.containsCardNumber() || knownCredential ||
    credentialField.containsMatchIn(words()) || value.containsCardNumber()

private const val MASK = "••••"
private val approvalMethods = setOf("GET", "POST", "PUT", "PATCH", "DELETE")
private val capturedMethods = setOf("POST", "PUT", "PATCH")
private val acronymBoundary = Regex("([A-Z])([A-Z][a-z])")
private val camelBoundary = Regex("([a-z0-9])([A-Z])")
private val fieldSeparator = Regex("[^A-Za-z0-9]+")
// Keep credential names aligned with page-map privacy.js, with anti-CSRF fields masked in the preview.
private val credentialField = Regex(
    "(?i)\\b(?:pass(?:word|wd|phrase|code|key)|otp|pin|cv[cvn]|cid|pan|" +
        "(?:one ?time|verification|2fa|mfa|security|access|auth(?:entication)?|confirmation) ?(?:code|number|token|pin)|" +
        "(?:cc|credit|debit|payment|card) ?(?:num(?:ber)?|no|expiry|expiration|code|holder|cvc|cvv|month|year)|" +
        "credit ?card|debit ?card|user ?name|login|secret|api ?key|private ?key|upi ?(?:id|pin))\\b",
)
private val privateField = Regex("(?i)csrf|xsrf|nonce|token|authenticity")
