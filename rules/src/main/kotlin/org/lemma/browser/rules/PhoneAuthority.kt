// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.nio.charset.StandardCharsets
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Claims for one time-bounded exception to the built-in class default. */
data class RelaxationStatement(
    val keyId: String,
    val request: RuleRequest,
    val defaultsRevision: String,
    val from: Decision,
    val to: Decision,
    val issuedAtEpochSecond: Long,
    val expiresAtEpochSecond: Long,
) {
    /** Fixed-order canonical bytes. The delimiter is unavailable in any accepted field. */
    fun signingBytes(): ByteArray = listOf(
        "org.lemma.browser.rules/class-relaxation/v1",
        keyId,
        request.ownerId,
        request.phoneId,
        request.sessionId,
        request.policyRevision,
        defaultsRevision,
        request.origin.value,
        request.action.wireName,
        request.preset.wireName,
        from.wireName,
        to.wireName,
        issuedAtEpochSecond.toString(),
        expiresAtEpochSecond.toString(),
    ).joinToString(separator = "\n", postfix = "\n").toByteArray(StandardCharsets.US_ASCII)
}

data class SignedRelaxation(val statement: RelaxationStatement, val signatureBase64: String)

/** A single active key selected from the host's verified phone enrollment. */
class PhoneAuthority private constructor(
    private val ownerId: String,
    private val phoneId: String,
    private val keyId: String,
    private val key: ECPublicKey,
) {
    internal fun verifies(
        proof: SignedRelaxation,
        request: RuleRequest,
        defaultsRevision: String,
        baseline: Decision,
        now: Long,
    ): Boolean {
        val claims = proof.statement
        if (ownerId != request.ownerId || phoneId != request.phoneId || keyId != claims.keyId ||
            claims.request != request || claims.defaultsRevision != defaultsRevision ||
            claims.from != baseline || claims.to <= baseline ||
            !withinLifetime(claims, now) || proof.signatureBase64.length !in 12..104
        ) return false

        return try {
            val signature = Base64.getDecoder().decode(proof.signatureBase64)
            if (signature.size !in 8..72 || Base64.getEncoder().encodeToString(signature) != proof.signatureBase64) {
                return false
            }
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(claims.signingBytes())
                verify(signature)
            }
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    companion object {
        private const val MAX_LIFETIME_SECONDS = 300L

        /** Parses a host-pinned DER SubjectPublicKeyInfo. Proof payloads never supply this key. */
        fun fromPinnedKey(ownerId: String, phoneId: String, keyId: String, publicKey: ByteArray): PhoneAuthority? {
            if (!isRuleId(ownerId) || !isRuleId(phoneId) || !isRuleId(keyId) || publicKey.size !in 1..128) {
                return null
            }
            return try {
                val key = KeyFactory.getInstance("EC")
                    .generatePublic(X509EncodedKeySpec(publicKey)) as? ECPublicKey ?: return null
                val expected = AlgorithmParameters.getInstance("EC").run {
                    init(ECGenParameterSpec("secp256r1"))
                    getParameterSpec(ECParameterSpec::class.java)
                }
                val actual = key.params
                if (actual.curve != expected.curve || actual.generator != expected.generator ||
                    actual.order != expected.order || actual.cofactor != expected.cofactor
                ) return null
                PhoneAuthority(ownerId, phoneId, keyId, key)
            } catch (_: GeneralSecurityException) {
                null
            }
        }

        private fun withinLifetime(claims: RelaxationStatement, now: Long): Boolean =
            claims.issuedAtEpochSecond >= 0 && claims.issuedAtEpochSecond <= now &&
                now < claims.expiresAtEpochSecond &&
                claims.expiresAtEpochSecond - claims.issuedAtEpochSecond <= MAX_LIFETIME_SECONDS
    }
}
