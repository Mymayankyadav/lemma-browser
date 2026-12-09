// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.nio.charset.StandardCharsets.US_ASCII

sealed class SiteGrantDuration(val wireName: String) {
    data class Session(val sessionId: String) : SiteGrantDuration("session")
    data object UntilRevoked : SiteGrantDuration("until-revoked")
}

/** Claims for granting one exact origin its policy group. */
data class SiteGrant(
    val grantId: String,
    val ownerId: String,
    val phoneId: String,
    val origin: Origin,
    val group: SiteGroup,
    val duration: SiteGrantDuration,
    val issuedAtEpochSecond: Long,
    val expiresAtEpochSecond: Long,
    val defaultsRevision: String,
) {
    internal fun isValid(): Boolean {
        if (!isRuleId(grantId) || !isRuleId(ownerId) || !isRuleId(phoneId) || !isRuleRevision(defaultsRevision) ||
            group == SiteGroup.TRANSACTION || issuedAtEpochSecond < 0 || expiresAtEpochSecond <= issuedAtEpochSecond
        ) return false

        return when (duration) {
            is SiteGrantDuration.Session -> isRuleId(duration.sessionId) &&
                expiresAtEpochSecond - issuedAtEpochSecond <= MAX_SESSION_LIFETIME_SECONDS
            SiteGrantDuration.UntilRevoked -> expiresAtEpochSecond == UNTIL_REVOKED_EXPIRES_AT_EPOCH_SECOND
        }
    }

    /** Exact SHA256withECDSA input for the enrolled rules key. */
    fun signingBytes(): ByteArray {
        require(isValid()) { "Invalid site grant" }
        return listOf(
            "org.lemma.browser.rules/site-grant/v1",
            grantId,
            ownerId,
            phoneId,
            origin.value,
            group.wireName,
            duration.wireName,
            (duration as? SiteGrantDuration.Session)?.sessionId.orEmpty(),
            issuedAtEpochSecond.toString(),
            expiresAtEpochSecond.toString(),
            defaultsRevision,
        ).joinToString(separator = "\n", postfix = "\n").toByteArray(US_ASCII)
    }

    /** The enrolled per-use approval key signs the same claims in a separate domain. */
    fun approvalSigningBytes(approvalKeyId: String): ByteArray {
        require(isRuleId(approvalKeyId)) { "Invalid approval key ID" }
        val prefix = "org.lemma.browser.rules/site-grant-approval/v1\n$approvalKeyId\n"
        return prefix.toByteArray(US_ASCII) + signingBytes()
    }

    companion object {
        /** 9999-12-31T23:59:59Z. */
        const val UNTIL_REVOKED_EXPIRES_AT_EPOCH_SECOND = 253_402_300_799L
        private const val MAX_SESSION_LIFETIME_SECONDS = 86_400L

        /** Exact B27 signed frame transported by the phone. Signature verification stays in PhoneAuthority. */
        fun fromSigningBytes(bytes: ByteArray): SiteGrant? {
            if (bytes.size !in 1..1024) return null
            val fields = bytes.toString(US_ASCII).split('\n')
            if (fields.size != 12 || fields.first() != "org.lemma.browser.rules/site-grant/v1" ||
                fields.last().isNotEmpty()
            ) return null
            val origin = Origin.parse(fields[4]) ?: return null
            val group = SiteGroup.entries.firstOrNull { it.wireName == fields[5] } ?: return null
            val duration = when (fields[6]) {
                "session" -> SiteGrantDuration.Session(fields[7])
                "until-revoked" -> SiteGrantDuration.UntilRevoked
                else -> return null
            }
            val grant = SiteGrant(fields[1], fields[2], fields[3], origin, group, duration,
                fields[8].toLongOrNull() ?: return null, fields[9].toLongOrNull() ?: return null, fields[10])
            return grant.takeIf { it.isValid() && it.signingBytes().contentEquals(bytes) }
        }
    }
}

/** Both P-256 SHA-256 ECDSA signatures use canonical DER and padded Base64. */
data class SignedSiteGrant(
    val statement: SiteGrant,
    val signatureBase64: String,
    val passkeySignatureBase64: String? = null,
)
