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
        action.handoff()?.let { return it }
        return when (action) {
            ClassifiedAction.EXTERNAL, ClassifiedAction.ACCOUNT_CHANGE, ClassifiedAction.UPLOAD,
            // B11 has fixed blocks for send and account creation. A generic form rule cannot grant them.
            ClassifiedAction.SEND, ClassifiedAction.ACCOUNT_CREATE -> StepPermission.Block
            ClassifiedAction.CART, ClassifiedAction.DELETE -> askForWrite(context)
            else -> base.evaluate(context)
        }
    }

    private fun askForWrite(context: StepContext): StepPermission {
        val target = context.target
        if (context.step.kind != StepKind.CLICK || target?.previewComplete != true) return StepPermission.Block
        val expected = if (target.destination == null && target.formMethod == null) expectedScriptWrite(context) else null
        val source = context.page.ruleOrigin() ?: return StepPermission.Block
        val destination = (expected?.uri ?: context.destination ?: target.destination)?.let {
            it.ruleOrigin() ?: return StepPermission.Block
        }
        for (origin in listOfNotNull(source, destination).distinct()) {
            val rules = inputs(origin, ActionClass.FORM_SUBMIT) ?: return StepPermission.Block
            if (rules.request.origin != origin || rules.request.action != ActionClass.FORM_SUBMIT ||
                engine.evaluate(rules.request, rules.site, rules.session, rules.relaxation) == Decision.BLOCKED
            ) return StepPermission.Block
        }
        return StepPermission.Ask(awaitRequest = target.formMethod != null || expected != null, expectedWrite = expected)
    }
}
