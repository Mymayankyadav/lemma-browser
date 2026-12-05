// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation
import java.net.URI
import java.util.Locale

data class DriveRuleInputs(
    val request: RuleRequest,
    val site: ScopedRule? = null,
    val session: ScopedRule? = null,
    val relaxation: SignedRelaxation? = null,
    val approvedInSetup: Boolean = false,
)

/** The rule engine supplies policy. The host supplies its authenticated phone/session context and classifier. */
class DriveRulePolicy(
    private val engine: RuleEngine,
    private val inputs: (Origin, ActionClass) -> DriveRuleInputs?,
    private val expectedScriptWrite: (StepContext) -> RequestEndpoint? = { null },
    private val classifyTarget: (StepTarget) -> ActionClass?,
) : DrivePolicy {
    override fun evaluate(context: StepContext): StepPermission {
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
        val expected = if (action == ActionClass.FORM_SUBMIT && target?.formMethod == null) expectedScriptWrite(context) else null
        val destination = (expected?.uri ?: context.destination)?.let { canonicalOrigin(it) ?: return StepPermission.Block }
        val permissions = listOfNotNull(source, destination).distinct().associateWith { evaluateOrigin(it, action) }
        if (permissions.values.any { it == StepPermission.Block }) return StepPermission.Block
        val asks = permissions.mapNotNull { (origin, permission) ->
            (permission as? StepPermission.Ask)?.let { origin to it }
        }
        if (asks.isEmpty()) return StepPermission.Allow
        val awaitRequest = action == ActionClass.FORM_SUBMIT
        if (awaitRequest && target?.formMethod == null && expected == null) return StepPermission.Block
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
