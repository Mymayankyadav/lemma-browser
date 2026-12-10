// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.time.Clock
import java.util.Base64
import org.lemma.browser.lookups.ProvenancePublisherPolicy
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PhoneAuthority
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleScope
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedSiteGrant
import org.lemma.browser.rules.SiteGrant

/** A5/A18 enrollment supplied by the Android device/profile owner, separately from grant evidence. */
internal data class CanaryPhoneEnrollment(
    val owner: String, val phone: String, val session: String,
    val rulesKeyId: String, val rulesSpki: String, val approvalKeyId: String, val approvalSpki: String,
) {
    fun authority(): PhoneAuthority? {
        val rules = decodeBase64(rulesSpki, 128) ?: return null
        val approval = decodeBase64(approvalSpki, 128) ?: return null
        return PhoneAuthority.fromPinnedKey(owner, phone, rulesKeyId, rules)?.withPinnedPasskey(approvalKeyId, approval)
    }
}

/** The same canonical B27 statement, rules signature and approval signature as the interoperability vectors. */
internal data class CanarySiteProof(val statement: String, val rulesSignature: String, val approvalSignature: String) {
    fun grant(): SignedSiteGrant? {
        val claims = SiteGrant.fromSigningBytes(decodeBase64(statement, 1536) ?: return null) ?: return null
        return SignedSiteGrant(claims, rulesSignature, approvalSignature)
    }
}

internal data class CanarySitePolicy(
    val blockedOrigins: String = "",
    val enrollment: CanaryPhoneEnrollment? = null,
    val grants: List<CanarySiteProof> = emptyList(),
    val revokedIds: Set<String> = emptySet(),
)

/** The current policy is read again before every guarded action. Page content never supplies these inputs. */
internal object CanaryProvenanceRules {
    // Reference sources installed only in the standalone canary. An enrolled phone uses its own B27 revision.
    private val references = listOf(
        "commons.wikimedia.org", "upload.wikimedia.org", "en.wikipedia.org", "www.reuters.com", "reuters.com",
        "apnews.com", "www.afp.com", "afp.com", "www.metmuseum.org", "images.metmuseum.org", "www.si.edu",
        "americanart.si.edu", "ids.si.edu", "www.loc.gov", "tile.loc.gov", "www.getty.edu", "www.europeana.eu",
    )
    private val standaloneDefaults by lazy {
        val bundled = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader(Charsets.US_ASCII).use { it.readText() }
        RuleDefaults.parse(bundled.trimEnd() + "\n" + references.joinToString("\n", postfix = "\n") {
            "  https://$it: reference"
        })
    }
    private val ruleId = Regex("[a-z0-9_-]{1,64}")

    fun bind(
        localOwner: String, localPhone: String, localSession: String,
        clock: Clock = Clock.systemUTC(),
        current: () -> CanarySitePolicy?,
    ): ProvenancePublisherPolicy? {
        val initial = current() ?: return null
        val phone = initial.enrollment
        val defaults = if (phone == null) standaloneDefaults else RuleDefaults.bundled()
        val authority = if (phone == null) null else phone.authority() ?: return null
        val engine = RuleEngine(defaults, authority, clock)
        return ProvenancePublisherPolicy(engine) { origin, action ->
            val state = current() ?: return@ProvenancePublisherPolicy null
            if (state.enrollment != phone || state.grants.size > 64 || state.revokedIds.any { !ruleId.matches(it) } ||
                (phone == null && (state.grants.isNotEmpty() || state.revokedIds.isNotEmpty()))
            ) return@ProvenancePublisherPolicy null
            val denied = state.blockedOrigins.words().map { Origin.parse(it) ?: return@ProvenancePublisherPolicy null }
            val grants = state.grants.map { it.grant() ?: return@ProvenancePublisherPolicy null }
            val preset = if (action == ActionClass.READ) Preset.READ_ONLY else Preset.STANDARD
            val request = RuleRequest(phone?.owner ?: localOwner, phone?.phone ?: localPhone,
                phone?.session ?: localSession, defaults.revision, origin, action, preset)
            val block = if (origin in denied) ScopedRule(request.ownerId, origin, action, RuleScope.SITE, null,
                Decision.BLOCKED) else null
            ProvenancePublisherPolicy.Rules(request, approvedInSession = action == ActionClass.READ,
                siteRule = block, grants = grants, revokedGrantIds = state.revokedIds)
        }
    }

    fun String.words(): List<String> = trim().takeIf(String::isNotEmpty)?.split(Regex("\\s+")).orEmpty()
}

private fun decodeBase64(value: String, limit: Int): ByteArray? {
    if (value.length !in 1..limit) return null
    return runCatching { Base64.getDecoder().decode(value) }.getOrNull()
        ?.takeIf { Base64.getEncoder().encodeToString(it) == value }
}
