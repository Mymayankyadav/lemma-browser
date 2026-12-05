// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.RuleEngine

/** Applies the classifier before the ordinary B11/BF2 policy. This object grants no session authority. */
class ClassifiedDrivePolicy(
    internal val classifier: DriveClassifier,
    private val engine: RuleEngine,
    private val inputs: (Origin, ActionClass) -> DriveRuleInputs?,
    private val expectedScriptWrite: (StepContext) -> RequestEndpoint? = { null },
) : DrivePolicy {
    private val base = DriveRulePolicy(engine, inputs, expectedScriptWrite) { target ->
        if (target.downloadTarget) ActionClass.DOWNLOAD else ActionClass.READ
    }

    override fun evaluate(context: StepContext): StepPermission {
        val action = classifier.classify(context)
        action.restriction()?.let { return it }
        return if (action == ClassifiedAction.CART) askForCart(context) else base.evaluate(context)
    }

    private fun ClassifiedAction.restriction(): StepPermission? = handoff() ?: when (this) {
        ClassifiedAction.EXTERNAL, ClassifiedAction.UPLOAD -> StepPermission.Block
        // B22 requires step-bound passkeys for these actions. This runner has no passkey verifier.
        ClassifiedAction.SEND, ClassifiedAction.ACCOUNT_CREATE, ClassifiedAction.ACCOUNT_CHANGE,
        ClassifiedAction.DELETE -> StepPermission.Block
        else -> null
    }

    private fun askForCart(context: StepContext): StepPermission {
        val target = context.target
        if (context.step.kind != StepKind.CLICK || target?.previewComplete != true) return StepPermission.Block
        val capturedMethod = target.requestMethod
        val expected = when {
            target.formMethod != null -> null
            capturedMethod != null -> {
                // StepRunner compares this endpoint with the trusted plan before offering approval.
                val destination = target.destination?.takeIf { it == context.destination } ?: return StepPermission.Block
                try {
                    RequestEndpoint(capturedMethod, destination)
                } catch (_: IllegalArgumentException) {
                    return StepPermission.Block
                }
            }
            target.destination == null -> expectedScriptWrite(context)
            else -> null
        }
        if (expected != null && capturedMethod == null) {
            val planned = context.copy(destination = expected.uri,
                target = target.copy(destination = expected.uri, requestMethod = expected.method))
            classifier.classify(planned).restriction()?.let { return it }
        }
        val source = context.page.ruleOrigin() ?: return StepPermission.Block
        val destination = (expected?.uri ?: context.destination ?: target.destination)?.let {
            it.ruleOrigin() ?: return StepPermission.Block
        }
        for (origin in listOfNotNull(source, destination).distinct()) {
            val rules = inputs(origin, ActionClass.FORM_SUBMIT) ?: return StepPermission.Block
            if (rules.request.origin != origin || rules.request.action != ActionClass.FORM_SUBMIT) return StepPermission.Block
            when (engine.evaluate(rules.request, rules.site, rules.session, rules.relaxation)) {
                Decision.BLOCKED, Decision.PASSKEY -> return StepPermission.Block
                Decision.ASK_EVERY_TIME, Decision.SESSION_ONLY, Decision.ALLOW -> Unit
            }
        }
        return StepPermission.Ask(awaitRequest = target.formMethod != null || expected != null, expectedWrite = expected)
    }
}
