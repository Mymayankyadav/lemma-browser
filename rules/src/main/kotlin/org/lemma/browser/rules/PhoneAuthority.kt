// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.math.BigInteger
import java.nio.charset.StandardCharsets.US_ASCII
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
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
    /** Exact SHA256withECDSA input shared with A5. The fixed-order ASCII statement ends with LF. */
    fun signingBytes(): ByteArray {
        require(isRuleId(keyId) && request.isValid() && isRuleRevision(defaultsRevision)) {
            "Invalid signed rules context"
        }
        return listOf(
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
        ).joinToString(separator = "\n", postfix = "\n").toByteArray(US_ASCII)
    }

    /** The enrolled per-use approval key signs this frame for the same policy change. */
    fun approvalSigningBytes(approvalKeyId: String): ByteArray {
        require(isRuleId(approvalKeyId)) { "Invalid approval key ID" }
        val prefix = "org.lemma.browser.rules/class-relaxation-approval/v1\n$approvalKeyId\n"
        return prefix.toByteArray(US_ASCII) + signingBytes()
    }
}

/** Both SHA-256 ECDSA signatures use canonical DER and standard padded Base64. */
data class SignedRelaxation(
    val statement: RelaxationStatement,
    val signatureBase64: String,
    val passkeySignatureBase64: String? = null,
)

/** Keys selected from the host's verified enrollment for the current owner and phone. */
class PhoneAuthority private constructor(
    private val ownerId: String,
    private val phoneId: String,
    private val rulesKey: PinnedKey,
    private val approvalKey: PinnedKey? = null,
) {
    /** Pin the same phone's A18 approval key, enrolled to require authentication on every use. */
    fun withPinnedPasskey(keyId: String, publicKey: ByteArray): PhoneAuthority? {
        val pinned = parsePinnedKey(keyId, publicKey) ?: return null
        if (pinned.id == rulesKey.id || pinned.key.w == rulesKey.key.w) return null
        return PhoneAuthority(ownerId, phoneId, rulesKey, pinned)
    }

    internal fun verifies(
        proof: SignedRelaxation,
        request: RuleRequest,
        defaultsRevision: String,
        baseline: Decision,
        now: Long,
    ): Boolean {
        val claims = proof.statement
        val passkey = approvalKey ?: return false
        val approvalSignature = proof.passkeySignatureBase64 ?: return false
        if (ownerId != request.ownerId || phoneId != request.phoneId || rulesKey.id != claims.keyId ||
            claims.request != request || claims.defaultsRevision != defaultsRevision ||
            claims.from != baseline || claims.to <= baseline ||
            !request.action.accepts(claims.to) || !withinLifetime(claims, now) ||
            now - claims.issuedAtEpochSecond >= APPROVAL_LIFETIME_SECONDS
        ) return false

        return rulesKey.verifies(proof.signatureBase64, claims.signingBytes()) &&
            passkey.verifies(approvalSignature, claims.approvalSigningBytes(passkey.id))
    }

    internal fun verifies(
        proof: SignedSiteGrant,
        request: RuleRequest,
        defaultsRevision: String,
        now: Long,
    ): Boolean {
        val claims = proof.statement
        val passkey = approvalKey ?: return false
        val approvalSignature = proof.passkeySignatureBase64 ?: return false
        val duration = claims.duration
        if (ownerId != request.ownerId || phoneId != request.phoneId ||
            claims.ownerId != request.ownerId || claims.phoneId != request.phoneId ||
            claims.origin != request.origin || claims.defaultsRevision != defaultsRevision ||
            (duration is SiteGrantDuration.Session && duration.sessionId != request.sessionId) ||
            !claims.isValid() || now < claims.issuedAtEpochSecond || now >= claims.expiresAtEpochSecond
        ) return false

        return rulesKey.verifies(proof.signatureBase64, claims.signingBytes()) &&
            passkey.verifies(approvalSignature, claims.approvalSigningBytes(passkey.id))
    }

    private data class PinnedKey(val id: String, val key: ECPublicKey) {
        fun verifies(encoded: String, bytes: ByteArray): Boolean {
            if (encoded.length !in 12..96) return false
            return try {
                val signature = Base64.getDecoder().decode(encoded)
                if (!isCanonicalSignature(signature, key.params.order) ||
                    Base64.getEncoder().encodeToString(signature) != encoded
                ) return false
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(key)
                    update(bytes)
                    verify(signature)
                }
            } catch (_: GeneralSecurityException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }

    companion object {
        private const val MAX_LIFETIME_SECONDS = 300L
        private const val APPROVAL_LIFETIME_SECONDS = 60L

        // DER SubjectPublicKeyInfo for id-ecPublicKey, named secp256r1, uncompressed 32-byte coordinates.
        private val P256_SPKI_PREFIX = byteArrayOf(
            0x30, 0x59, 0x30, 0x13,
            0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01,
            0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07,
            0x03, 0x42, 0x00, 0x04,
        )

        /** Pin the A5 rules key. Relaxations and site grants also require the approval enrollment. */
        fun fromPinnedKey(ownerId: String, phoneId: String, keyId: String, publicKey: ByteArray): PhoneAuthority? {
            if (!isRuleId(ownerId) || !isRuleId(phoneId)) return null
            val pinned = parsePinnedKey(keyId, publicKey) ?: return null
            return PhoneAuthority(ownerId, phoneId, pinned)
        }

        private fun parsePinnedKey(keyId: String, publicKey: ByteArray): PinnedKey? {
            if (!isRuleId(keyId) || publicKey.size != P256_SPKI_PREFIX.size + 64) return null
            val spki = publicKey.copyOf()
            if (!P256_SPKI_PREFIX.indices.all { spki[it] == P256_SPKI_PREFIX[it] }) return null

            return try {
                val key = KeyFactory.getInstance("EC")
                    .generatePublic(X509EncodedKeySpec(spki)) as? ECPublicKey ?: return null
                if (!spki.contentEquals(key.encoded) || !isValidP256Key(key)) return null
                PinnedKey(keyId, key)
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun isValidP256Key(key: ECPublicKey): Boolean {
            val expected = AlgorithmParameters.getInstance("EC").run {
                init(ECGenParameterSpec("secp256r1"))
                getParameterSpec(ECParameterSpec::class.java)
            }
            val actual = key.params ?: return false
            if (actual.curve != expected.curve || actual.generator != expected.generator ||
                actual.order != expected.order || actual.cofactor != expected.cofactor
            ) return false

            val curve = expected.curve
            val prime = (curve.field as? ECFieldFp)?.p ?: return false
            val point = key.w ?: return false
            val x = point.affineX ?: return false
            val y = point.affineY ?: return false
            if (x.signum() < 0 || y.signum() < 0 || x >= prime || y >= prime) return false
            val expectedY2 = x.pow(3).add(curve.a.multiply(x)).add(curve.b).mod(prime)
            return y.pow(2).mod(prime) == expectedY2
        }

        private fun isCanonicalSignature(signature: ByteArray, order: BigInteger): Boolean {
            if (signature.size !in 8..72 || signature[0] != 0x30.toByte() ||
                signature[1].toInt() != signature.size - 2
            ) return false

            var offset = 2
            repeat(2) {
                if (offset + 2 > signature.size || signature[offset] != 0x02.toByte()) return false
                val length = signature[offset + 1].toInt()
                offset += 2
                if (length !in 1..33 || offset + length > signature.size || signature[offset] < 0 ||
                    (length > 1 && signature[offset] == 0.toByte() && signature[offset + 1] >= 0)
                ) return false
                val scalar = BigInteger(1, signature.copyOfRange(offset, offset + length))
                if (scalar.signum() == 0 || scalar >= order) return false
                offset += length
            }
            return offset == signature.size
        }

        private fun withinLifetime(claims: RelaxationStatement, now: Long): Boolean =
            claims.issuedAtEpochSecond >= 0 && claims.issuedAtEpochSecond <= now &&
                now < claims.expiresAtEpochSecond &&
                claims.expiresAtEpochSecond - claims.issuedAtEpochSecond <= MAX_LIFETIME_SECONDS
    }
}
