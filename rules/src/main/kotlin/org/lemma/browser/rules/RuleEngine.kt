// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.net.URI
import java.net.URISyntaxException
import java.time.Clock

/** Declaration order is used to select the strictest applicable decision. */
enum class Decision(val wireName: String) {
    BLOCKED("blocked"),
    ASK_EVERY_TIME("ask-every-time"),
    SESSION_ONLY("session-only"),
    ALLOW("allow"),
    ;

    internal fun tighten(other: Decision): Decision = minOf(this, other)
}

/** A closed input vocabulary. Adding a class requires changing both defaults and their schema. */
enum class ActionClass(val wireName: String, val permanentlyBlocked: Boolean = false) {
    NAVIGATE("navigate"),
    READ("read"),
    DOWNLOAD("download"),
    FIELD_EDIT("field.edit"),
    FORM_SUBMIT("form.submit"),
    UPLOAD("upload"),
    SIGN_IN("account.sign_in"),
    SENSITIVE_INPUT("sensitive.input", true),
    SEND("send", true),
    ACCOUNT_CREATE("account.create", true),
    ORDER("order", true),
    PAYMENT("payment", true),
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
        ownerId == request.ownerId && origin == request.origin && action == request.action &&
            scope == expectedScope && sessionId == when (expectedScope) {
                RuleScope.SITE -> null
                RuleScope.SESSION -> request.sessionId
            }
}

/**
 * Evaluates policy only. The trusted caller must enforce ask/session conditions, action classification
 * and the owner's Stop before using the returned decision.
 */
class RuleEngine(
    private val defaults: RuleDefaults,
    private val phoneAuthority: PhoneAuthority? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun evaluate(
        request: RuleRequest?,
        siteRule: ScopedRule? = null,
        sessionRule: ScopedRule? = null,
        relaxation: SignedRelaxation? = null,
    ): Decision {
        if (request == null || !request.isValid() || request.action.permanentlyBlocked) return Decision.BLOCKED
        val group = defaults.groupFor(request.origin) ?: return Decision.BLOCKED
        if (siteRule?.appliesTo(request, RuleScope.SITE) == false ||
            sessionRule?.appliesTo(request, RuleScope.SESSION) == false
        ) return Decision.BLOCKED

        val baseline = defaults.classDecision(request.action)
        val permittedBaseline = if (relaxation == null) {
            baseline
        } else {
            if (phoneAuthority?.verifies(relaxation, request, defaults.revision, baseline, clock.instant().epochSecond)
                != true
            ) return Decision.BLOCKED
            relaxation.statement.to
        }

        return permittedBaseline
            .tighten(defaults.presetDecision(request.preset, request.action))
            .tighten(defaults.groupDecision(group, request.action))
            .tighten(siteRule?.decision ?: Decision.ALLOW)
            .tighten(sessionRule?.decision ?: Decision.ALLOW)
    }
}
