// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.net.URI
import java.net.URISyntaxException
import java.time.Clock

/** Declaration order is used to select the strictest applicable decision. */
enum class Decision(val wireName: String) {
    BLOCKED("blocked"),
    PASSKEY("passkey"),
    ASK_EVERY_TIME("ask-every-time"),
    SESSION_ONLY("session-only"),
    ALLOW("allow"),
    ;

    internal fun tighten(other: Decision): Decision = minOf(this, other)
}

/** A closed input vocabulary. Adding a class requires changing both defaults and their schema. */
enum class ActionClass(
    val wireName: String,
    val permanentlyBlocked: Boolean = false,
    val requiresPasskey: Boolean = false,
) {
    NAVIGATE("navigate"),
    READ("read"),
    DOWNLOAD("download"),
    FIELD_EDIT("field.edit"),
    FORM_SUBMIT("form.submit"),
    UPLOAD("upload"),
    SIGN_IN("account.sign_in"),
    SENSITIVE_INPUT("sensitive.input", permanentlyBlocked = true),
    SEND("send", requiresPasskey = true),
    ACCOUNT_CREATE("account.create", requiresPasskey = true),
    ORDER("order", requiresPasskey = true),
    PAYMENT("payment", permanentlyBlocked = true),
    DELETE("delete", requiresPasskey = true),
    ACCOUNT_CHANGE("account.change", requiresPasskey = true),
    SECRET_FILL_CODE("secret.fill.code", requiresPasskey = true),
    SECRET_FILL_PASSWORD("secret.fill.password", requiresPasskey = true),
    MEDIA_SAVE("media.save"),
    ;

    internal fun accepts(decision: Decision): Boolean = when {
        permanentlyBlocked -> decision == Decision.BLOCKED
        requiresPasskey -> decision == Decision.BLOCKED || decision == Decision.PASSKEY
        this == MEDIA_SAVE -> decision in setOf(Decision.BLOCKED, Decision.ASK_EVERY_TIME, Decision.ALLOW)
        else -> true
    }
}

enum class SiteGroup(val wireName: String) {
    REFERENCE("reference"),
    GENERAL("general"),
    TRANSACTION("transaction"),
}

enum class Preset(val wireName: String) {
    STANDARD("standard"),
    READ_ONLY("read-only"),
}

enum class RuleScope(val wireName: String) {
    SITE("site"),
    SESSION("session"),
}

/** Canonical exact HTTPS origin. Callers must normalize their URLs before crossing this boundary. */
@JvmInline
value class Origin private constructor(val value: String) {
    internal val host: String get() = value.removePrefix("https://").substringBefore(':')

    companion object {
        private val exactHttps = Regex("""https://[a-z0-9][a-z0-9.\-]{0,252}(?::[1-9][0-9]{0,4})?""")

        fun parse(value: String): Origin? {
            if (!exactHttps.matches(value)) return null
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                return null
            }
            val host = uri.host ?: return null
            val labels = host.split('.')
            if (labels.size < 2 ||
                labels.any { it.length !in 1..63 || it.startsWith('-') || it.endsWith('-') } ||
                labels.last().first() !in 'a'..'z' ||
                uri.port == 443 || uri.port > 65535
            ) return null
            return Origin(value)
        }
    }
}

internal fun isRuleId(value: String): Boolean =
    value.length in 1..64 && value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

internal fun isRuleRevision(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

/** Supplied by the trusted host from its current owner session and policy state. */
data class RuleRequest(
    val ownerId: String,
    val phoneId: String,
    val sessionId: String,
    val policyRevision: String,
    val origin: Origin,
    val action: ActionClass,
    val preset: Preset,
) {
    internal fun isValid(): Boolean =
        isRuleId(ownerId) && isRuleId(phoneId) && isRuleId(sessionId) && isRuleRevision(policyRevision)
}

data class ScopedRule(
    val ownerId: String,
    val origin: Origin,
    val action: ActionClass,
    val scope: RuleScope,
    val sessionId: String?,
    val decision: Decision,
) {
    internal fun appliesTo(request: RuleRequest, expectedScope: RuleScope): Boolean =
        ownerId == request.ownerId && origin == request.origin && action == request.action && action.accepts(decision) &&
            scope == expectedScope && sessionId == when (expectedScope) {
                RuleScope.SITE -> null
                RuleScope.SESSION -> request.sessionId
            }
}

/** Inputs for display and approval of an exact step. The digest is lowercase SHA-256 hex. */
@ConsistentCopyVisibility
data class PasskeyRequirement internal constructor(
    val action: ActionClass,
    val origin: Origin,
    val stepSummaryDigest: String,
)

enum class UnlistedOriginBlockReason(val wireName: String) {
    NOT_LISTED("notListed"),
    NEVER_ASK("neverAsk"),
    GRANT_INVALID("grantInvalid"),
}

@ConsistentCopyVisibility
data class RuleEvaluation internal constructor(
    val decision: Decision,
    val passkey: PasskeyRequirement? = null,
    val blockedReason: UnlistedOriginBlockReason? = null,
) {
    init {
        require((decision == Decision.PASSKEY) == (passkey != null))
        require(blockedReason == null || decision == Decision.BLOCKED)
    }
}

/**
 * Evaluates policy. The trusted caller must enforce the approval or session condition, action
 * classification and the owner's Stop before acting.
 */
class RuleEngine(
    private val defaults: RuleDefaults,
    private val phoneAuthority: PhoneAuthority? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val passkeyEnabled: Boolean = false,
) {
    /**
     * Whether the installed never-ask list permits requesting an AI site-access grant.
     * This is not a navigation, payment, or owner-gesture authorization predicate.
     */
    fun requestable(origin: Origin): Boolean = defaults.requestable(origin)

    /** D31 installs these engines for a read-only public image search. Their other actions use ordinary policy. */
    fun evaluateImageProviderRead(
        request: RuleRequest,
        siteRule: ScopedRule? = null,
        sessionRule: ScopedRule? = null,
        relaxation: SignedRelaxation? = null,
    ): Decision {
        if (!request.isValid() || request.preset != Preset.READ_ONLY || request.action != ActionClass.READ ||
            request.origin.value !in imageProviderOrigins || !requestable(request.origin)
        ) return Decision.BLOCKED
        val group = defaults.groupFor(request.origin) ?: SiteGroup.REFERENCE
        return evaluateGroup(request, null, group, siteRule, sessionRule, relaxation,
            lazy(LazyThreadSafetyMode.NONE) { clock.instant().epochSecond }).decision
    }

    /**
     * The owner-selected Lens JPEG upload is a separate, per-tap operation outside unattended lookup.
     * Its caller binds that tap to one POST and enforces this decision again at network release.
     */
    fun evaluateLensUploadAfterTap(
        request: RuleRequest,
        siteRule: ScopedRule? = null,
        sessionRule: ScopedRule? = null,
    ): Decision {
        if (!request.isValid() || request.preset != Preset.STANDARD || request.action != ActionClass.UPLOAD ||
            request.origin.value != LENS_ORIGIN || !requestable(request.origin) ||
            siteRule?.appliesTo(request, RuleScope.SITE) == false ||
            sessionRule?.appliesTo(request, RuleScope.SESSION) == false
        ) return Decision.BLOCKED
        val group = defaults.groupFor(request.origin) ?: SiteGroup.GENERAL
        return Decision.ASK_EVERY_TIME
            .tighten(defaults.presetDecision(request.preset, request.action))
            .tighten(defaults.groupDecision(group, request.action))
            .tighten(siteRule?.decision ?: Decision.ALLOW)
            .tighten(sessionRule?.decision ?: Decision.ALLOW)
    }

    /** Existing callers without an exact step summary fail closed on a passkey requirement. */
    fun evaluate(
        request: RuleRequest?,
        siteRule: ScopedRule? = null,
        sessionRule: ScopedRule? = null,
        relaxation: SignedRelaxation? = null,
        grants: List<SignedSiteGrant> = emptyList(),
        revokedGrantIds: Set<String> = emptySet(),
        hasMediaLicenceHint: Boolean = false,
    ): Decision = evaluateStep(request, null, siteRule, sessionRule, relaxation, grants, revokedGrantIds,
        hasMediaLicenceHint).decision

    /** The trusted host supplies the canonical, redacted bytes for the step it will display. */
    fun evaluateStep(
        request: RuleRequest?,
        canonicalStepSummary: ByteArray?,
        siteRule: ScopedRule? = null,
        sessionRule: ScopedRule? = null,
        relaxation: SignedRelaxation? = null,
        grants: List<SignedSiteGrant> = emptyList(),
        revokedGrantIds: Set<String> = emptySet(),
        hasMediaLicenceHint: Boolean = false,
    ): RuleEvaluation {
        if (request == null || !request.isValid() || request.action.permanentlyBlocked) {
            return RuleEvaluation(Decision.BLOCKED)
        }
        val now = lazy(LazyThreadSafetyMode.NONE) { clock.instant().epochSecond }
        val candidates by lazy(LazyThreadSafetyMode.NONE) { grants.filter { it.statement.origin == request.origin } }
        fun verifiedGrant() = candidates.firstOrNull {
            it.statement.grantId !in revokedGrantIds &&
                phoneAuthority?.verifies(it, request, defaults.revision, now.value) == true
        }
        // Installed policy is independent of grant requestability. Never use the
        // never-ask list as a navigation filter, including for installed transaction
        // sites. B24's owner-only handover is outside this AI policy API.
        val installedGroup = defaults.groupFor(request.origin)
        if (request.action == ActionClass.MEDIA_SAVE) {
            if (!defaults.supportsMediaSave) return RuleEvaluation(Decision.BLOCKED)
            if (!requestable(request.origin)) {
                return RuleEvaluation(Decision.BLOCKED, blockedReason = UnlistedOriginBlockReason.NEVER_ASK)
            }
            val baseline = if (hasMediaLicenceHint || RuleDefaults.isMediaArchiveHost(request.origin.host)) {
                defaults.classDecision(ActionClass.MEDIA_SAVE).tighten(Decision.ASK_EVERY_TIME)
            } else Decision.BLOCKED
            // The owner can save a licensed file from an ordinary, unlisted site. This action
            // does not grant that site to Drive or change any other action's origin policy.
            val group = installedGroup ?: if (candidates.isEmpty()) SiteGroup.GENERAL else {
                verifiedGrant()?.statement?.group
                    ?: return RuleEvaluation(Decision.BLOCKED, blockedReason = UnlistedOriginBlockReason.GRANT_INVALID)
            }
            return RuleEvaluation(decide(request, group,
                siteRule, sessionRule, relaxation, now, baseline))
        }
        if (installedGroup != null) {
            return evaluateGroup(request, canonicalStepSummary, installedGroup, siteRule, sessionRule, relaxation, now)
        }

        // Only an unlisted origin can obtain a group from a site grant.
        if (!requestable(request.origin)) {
            return RuleEvaluation(Decision.BLOCKED, blockedReason = UnlistedOriginBlockReason.NEVER_ASK)
        }
        if (candidates.isEmpty()) {
            return RuleEvaluation(Decision.BLOCKED, blockedReason = UnlistedOriginBlockReason.NOT_LISTED)
        }
        val grant = verifiedGrant() ?: return RuleEvaluation(Decision.BLOCKED, blockedReason = UnlistedOriginBlockReason.GRANT_INVALID)
        return evaluateGroup(request, canonicalStepSummary, grant.statement.group, siteRule, sessionRule, relaxation, now)
    }

    private fun evaluateGroup(
        request: RuleRequest,
        canonicalStepSummary: ByteArray?,
        group: SiteGroup,
        siteRule: ScopedRule?,
        sessionRule: ScopedRule?,
        relaxation: SignedRelaxation?,
        now: Lazy<Long>,
    ): RuleEvaluation {
        val decision = decide(request, group, siteRule, sessionRule, relaxation, now)
        if (decision != Decision.PASSKEY) return RuleEvaluation(decision)
        if (!passkeyEnabled || canonicalStepSummary == null || canonicalStepSummary.isEmpty()) {
            return RuleEvaluation(Decision.BLOCKED)
        }
        val requirement = PasskeyRequirement(request.action, request.origin, canonicalStepSummary.sha256Hex())
        return RuleEvaluation(decision, requirement)
    }

    private fun decide(
        request: RuleRequest,
        group: SiteGroup,
        siteRule: ScopedRule?,
        sessionRule: ScopedRule?,
        relaxation: SignedRelaxation?,
        now: Lazy<Long>,
        baseline: Decision = defaults.classDecision(request.action),
    ): Decision {
        val action = request.action
        if (siteRule?.appliesTo(request, RuleScope.SITE) == false ||
            sessionRule?.appliesTo(request, RuleScope.SESSION) == false
        ) return Decision.BLOCKED

        val permittedBaseline = if (relaxation == null) {
            baseline
        } else {
            if (phoneAuthority?.verifies(relaxation, request, defaults.revision, baseline, now.value) != true) {
                return Decision.BLOCKED
            }
            relaxation.statement.to
        }

        return permittedBaseline
            .tighten(defaults.presetDecision(request.preset, action))
            .tighten(defaults.groupDecision(group, action))
            .tighten(siteRule?.decision ?: Decision.ALLOW)
            .tighten(sessionRule?.decision ?: Decision.ALLOW)
    }

    private companion object {
        const val LENS_ORIGIN = "https://lens.google.com"
        val imageProviderOrigins = setOf(
            LENS_ORIGIN, "https://www.google.com", "https://www.bing.com", "https://tineye.com", "https://yandex.com",
        )
    }
}
