// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.approval

import org.lemma.browser.rules.PasskeyRequirement
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

class ApprovalFrame(val summary: ApprovalSummary, val nonce: String, val issuedAtMs: Long) {
    init {
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        require(issuedAtMs in 0..MAX_FRAME_TIME_MS - LIFETIME_MS)
    }

    val expiresAtMs = issuedAtMs + LIFETIME_MS
    val canonicalJson: String = canonicalJson(mapOf(
        "expiresAtMs" to expiresAtMs,
        "issuedAtMs" to issuedAtMs,
        "nonce" to nonce,
        "summary" to summary.json(),
        "summarySha256" to summary.digest,
        "type" to "lemma.browser.step-approval",
        "version" to 1,
    ))

    fun bytes(): ByteArray = canonicalJson.toByteArray(Charsets.UTF_8)

    companion object { const val LIFETIME_MS = 60_000L }
}

/** A18 supplies per-use authentication. Return a future whose cancellation dismisses its native prompt. */
fun interface ApprovalSigner {
    /** A null result means the owner declined. */
    fun sign(frame: ApprovalFrame): CompletionStage<ApprovalSignature?>
}

/** ASN.1 DER ECDSA signature. Copy at both boundaries so an approval cannot be changed in flight. */
class ApprovalSignature(der: ByteArray) {
    init { require(der.size in 8..72) }
    private val der = der.copyOf()
    fun bytes(): ByteArray = der.copyOf()
}

fun interface ApprovalVerifier {
    fun verify(frame: ApprovalFrame, signature: ApprovalSignature, enrolledPublicKey: PublicKey): Boolean
}

object P256ApprovalVerifier : ApprovalVerifier {
    private val p256 by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    override fun verify(frame: ApprovalFrame, signature: ApprovalSignature, enrolledPublicKey: PublicKey): Boolean {
        val params = (enrolledPublicKey as? ECPublicKey)?.params ?: return false
        return try {
            if (params.curve != p256.curve || params.generator != p256.generator ||
                params.order != p256.order || params.cofactor != p256.cofactor
            ) return false
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(enrolledPublicKey)
                update(frame.bytes())
                verify(signature.bytes())
            }
        } catch (_: GeneralSecurityException) {
            false
        }
    }
}

class SignedApproval(val frame: ApprovalFrame, val signature: ApprovalSignature)

/** One authority belongs to the trusted Drive host and uses the currently enrolled device key. */
class ApprovalAuthority(
    private val signer: ApprovalSigner,
    private val enrolledPublicKey: () -> PublicKey?,
    private val verifier: ApprovalVerifier = P256ApprovalVerifier,
    private val clock: Clock = Clock.systemUTC(),
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Issued(val frame: ApprovalFrame, val elapsedAtIssue: Long, val stillActive: () -> Boolean)
    private val random = SecureRandom()
    private val issued = mutableMapOf<String, Issued>()

    /** Call from the native approval action, after checking the tap guard. */
    fun requestSignature(summary: ApprovalSummary): CompletionStage<SignedApproval?> = requestSignature(summary) { true }

    @Synchronized
    internal fun requestSignature(summary: ApprovalSummary, stillActive: () -> Boolean): CompletableFuture<SignedApproval?> {
        val now = clock.millis()
        val elapsed = monotonicMillis()
        retireExpired(now, elapsed)
        val nonce = ByteArray(16).also(random::nextBytes).hex()
        val frame = ApprovalFrame(summary, nonce, now)
        if (!stillActive()) return CompletableFuture.completedFuture(null)
        check(issued.putIfAbsent(nonce, Issued(frame, elapsed, stillActive)) == null)
        return try {
            val native = signer.sign(frame).toCompletableFuture()
            val reply = native.whenComplete { signature, error ->
                if (signature == null || error != null) discard(frame)
            }.thenApply { signature -> signature?.let { SignedApproval(frame, it) } }
            reply.whenComplete { _, _ ->
                if (reply.isCancelled) {
                    discard(frame)
                    native.cancel(false)
                }
            }
            reply
        } catch (failure: RuntimeException) {
            discard(frame)
            throw failure
        }
    }

    /** Rebuild the summary and evaluate the live rule immediately before the trusted effect. */
    @Synchronized
    fun verifyAndConsume(
        approval: SignedApproval,
        current: ApprovalSummary,
        currentRequirement: () -> PasskeyRequirement?,
    ): Boolean {
        val frame = approval.frame
        val now = clock.millis()
        retireExpired(now, monotonicMillis())
        val record = issued[frame.nonce] ?: return false
        if (record.frame !== frame) return false
        issued.remove(frame.nonce)
        if (frame.summary.digest != current.digest || !current.isCodeCurrent(now)) return false
        val verified = try {
            val key = enrolledPublicKey() ?: return false
            val enrollment = key.encoded?.copyOf() ?: return false
            verifier.verify(frame, approval.signature, key) && current.matches(currentRequirement()) &&
                enrolledPublicKey()?.encoded?.contentEquals(enrollment) == true
        } catch (_: RuntimeException) {
            false
        }
        val afterVerification = clock.millis()
        return verified && record.isCurrent(afterVerification, monotonicMillis()) && current.isCodeCurrent(afterVerification)
    }

    @Synchronized
    fun discard(frame: ApprovalFrame) {
        if (issued[frame.nonce]?.frame === frame) issued.remove(frame.nonce)
    }

    private fun retireExpired(now: Long, elapsed: Long) {
        issued.values.removeAll { !it.isCurrent(now, elapsed) }
    }

    internal fun nowMillis(): Long = clock.millis()

    private fun Issued.isCurrent(now: Long, elapsed: Long): Boolean =
        now in frame.issuedAtMs until frame.expiresAtMs && elapsed - elapsedAtIssue in 0 until ApprovalFrame.LIFETIME_MS && stillActive()

    private fun ApprovalSummary.isCodeCurrent(now: Long): Boolean =
        details !is ApprovalDetails.Code || now in details.receivedAtMs until details.expiresAtMs
}
