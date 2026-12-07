// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PasskeyRequirement
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation
import org.lemma.browser.securefill.SecureFill
import java.net.URI
import java.util.Locale

data class DriveRuleInputs(
    val request: RuleRequest,
    val site: ScopedRule? = null,
    val session: ScopedRule? = null,
    val relaxation: SignedRelaxation? = null,
    val approvedInSetup: Boolean = false,
)

/** In-process capability that policy decorators may forward or deny. It never permits an ordinary step. */
internal class SecureFillPermission(val policy: DriveRulePolicy, val readPermission: StepPermission? = null) : StepPermission

/** The rule engine supplies policy. The host supplies its authenticated phone/session context and classifier. */
class DriveRulePolicy private constructor(
    private val engine: RuleEngine,
    private val inputs: (Origin, ActionClass) -> DriveRuleInputs?,
    private val expectedScriptWrite: (StepContext) -> RequestEndpoint?,
    private val classifyTarget: (StepTarget) -> ActionClass?,
    internal val secureFill: SecureFill?,
) : DrivePolicy {
    constructor(
        engine: RuleEngine,
        inputs: (Origin, ActionClass) -> DriveRuleInputs?,
        expectedScriptWrite: (StepContext) -> RequestEndpoint? = { null },
        classifyTarget: (StepTarget) -> ActionClass?,
    ) : this(engine, inputs, expectedScriptWrite, classifyTarget, null)

    /** The Drive host installs its trusted ports before constructing the seat. */
    fun withSecureFill(fill: SecureFill): DriveRulePolicy =
        DriveRulePolicy(engine, inputs, expectedScriptWrite, classifyTarget, fill)

    internal data class SecureRule(val request: RuleRequest, val requirement: PasskeyRequirement)

    internal fun secureRule(context: StepContext, summary: ByteArray): SecureRule? {
        val step = context.step as? DriveStep.SecureFill ?: return null
        if (secureFill == null || context.target?.ref != step.target || !context.target.sensitive ||
            context.destination != null || context.target.type.isBlank() || context.target.role.isBlank() ||
            !context.target.previewComplete
        ) return null
        val origin = canonicalOrigin(context.page) ?: return null
        if (context.target.destination?.let { canonicalOrigin(it) != origin } == true ||
            context.target.formMethod != null &&
                (context.target.formMethod !in setOf("get", "post") || context.target.destination == null)
        ) return null
        val action = step.secret.action
        val classified = classifyTarget(context.target)
        // A credential approval cannot relabel payment, upload, or another
        // privileged action. Generic sensitive-input detection is expected here.
        if (classified != ActionClass.SENSITIVE_INPUT &&
            (classified?.permanentlyBlocked == true ||
                classified?.requiresPasskey == true && classified != action || classified == ActionClass.UPLOAD)
        ) return null
        val rules = inputs(origin, action) ?: return null
        if (rules.request.origin != origin || rules.request.action != action) return null
        val decision = engine.evaluateStep(rules.request, summary, rules.site, rules.session, rules.relaxation)
        return decision.passkey?.let { SecureRule(rules.request, it) }
    }

    override fun evaluate(context: StepContext): StepPermission {
        if (context.step is DriveStep.SecureFill) {
            return if (secureFill != null) SecureFillPermission(this) else StepPermission.Block
        }
        val decision = evaluateOrdinary(context)
        return if (context.step == DriveStep.ReadMap && secureFill != null) SecureFillPermission(this, decision) else decision
    }

    private fun evaluateOrdinary(context: StepContext): StepPermission {
        val target = context.target
        val classified = target?.let(classifyTarget)
        val veto = classified?.takeIf {
            it.permanentlyBlocked || it.requiresPasskey || it == ActionClass.SIGN_IN || it == ActionClass.UPLOAD
        }
        val action = veto ?: when (context.step.kind) {
            StepKind.TYPE, StepKind.SELECT, StepKind.CHECK -> ActionClass.FIELD_EDIT
            StepKind.DOWNLOAD -> if (target?.downloadTarget == true && classified == ActionClass.DOWNLOAD) {
                ActionClass.DOWNLOAD
            } else return StepPermission.Block
            StepKind.SCROLL, StepKind.READ_MAP -> ActionClass.READ
            StepKind.CLICK -> {
                if (target == null || classified == null) return StepPermission.Block
                when {
                    !target.previewComplete -> return StepPermission.Block
                    target.formMethod != null -> ActionClass.FORM_SUBMIT
                    target.destination != null && classified == ActionClass.READ -> ActionClass.NAVIGATE
                    else -> classified
                }
            }
            else -> ActionClass.NAVIGATE
        }
        if (action in setOf(ActionClass.ORDER, ActionClass.PAYMENT, ActionClass.SENSITIVE_INPUT, ActionClass.SIGN_IN)) {
            return StepPermission.YourTurn(
                when (action) {
                    ActionClass.ORDER -> "Place the order yourself"
                    ActionClass.PAYMENT -> "Complete the payment yourself"
                    ActionClass.SIGN_IN -> "Sign in yourself"
                    else -> "Enter sensitive information yourself"
                },
                "Claude is paused while you finish this step.",
            )
        }
        val source = canonicalOrigin(context.page) ?: return StepPermission.Block
        val awaitRequest = action == ActionClass.FORM_SUBMIT
        val expected = if (awaitRequest && target?.formMethod == null) {
            expectedScriptWrite(context) ?: return StepPermission.Block
        } else null
        val destination = (expected?.uri ?: context.destination)?.let { canonicalOrigin(it) ?: return StepPermission.Block }
        val permissions = listOfNotNull(source, destination).distinct().associateWith { evaluateOrigin(it, action) }
        if (permissions.values.any { it == StepPermission.Block }) return StepPermission.Block
        val asks = permissions.mapNotNull { (origin, permission) ->
            (permission as? StepPermission.Ask)?.let { origin to it }
        }
        if (asks.isEmpty()) return if (expected == null) StepPermission.Allow else StepPermission.AllowRequest(expected)
        if (asks.any { it.second.sessionKey == null }) return StepPermission.Ask(awaitRequest = awaitRequest, expectedWrite = expected)
        return StepPermission.Ask(asks.mapNotNull { it.second.sessionKey }.joinToString("->"),
            asks.map { it.first.value }, awaitRequest, expected)
    }

    private fun evaluateOrigin(origin: Origin, action: ActionClass): StepPermission {
        val rules = inputs(origin, action) ?: return StepPermission.Block
        if (rules.request.origin != origin || rules.request.action != action) return StepPermission.Block
        return when (engine.evaluate(rules.request, rules.site, rules.session, rules.relaxation)) {
            Decision.BLOCKED, Decision.PASSKEY -> StepPermission.Block
            Decision.ASK_EVERY_TIME -> StepPermission.Ask()
            Decision.SESSION_ONLY -> if (rules.approvedInSetup) StepPermission.Allow
                else StepPermission.Ask("${rules.request.sessionId}|${rules.request.policyRevision}|${origin.value}|${action.wireName}")
            Decision.ALLOW -> StepPermission.Allow
        }
    }

    private fun canonicalOrigin(uri: URI): Origin? {
        if (!uri.isWebUri() || uri.scheme != "https") return null
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return Origin.parse("https://${uri.host.lowercase(Locale.ROOT)}$port")
    }
}
