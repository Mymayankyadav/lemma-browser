// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.matchesGetLink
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
    approvalMetadata: ((StepContext) -> DriveApprovalMetadata?)?,
    passkeyEnabled: Boolean = false,
) : DrivePolicy {
    constructor(
        classifier: DriveClassifier,
        engine: RuleEngine,
        inputs: (Origin, ActionClass) -> DriveRuleInputs?,
        expectedScriptWrite: (StepContext) -> RequestEndpoint? = { null },
    ) : this(classifier, engine, inputs, expectedScriptWrite, null)

    private val base = DriveRulePolicy(engine, inputs) { target ->
        when {
            target.editsFieldOnClick() -> ActionClass.FIELD_EDIT
            target.downloadTarget -> ActionClass.DOWNLOAD
            else -> ActionClass.READ
        }
    }
    private val passkeyPolicies = mapOf(
        ClassifiedAction.SEND to ActionClass.SEND,
        ClassifiedAction.ACCOUNT_CREATE to ActionClass.ACCOUNT_CREATE,
        ClassifiedAction.DELETE to ActionClass.DELETE,
    ).mapValues { (classified, action) ->
        DriveRulePolicy(engine, inputs, expectedScriptWrite, approvalMetadata = { context ->
            val metadata = approvalMetadata?.invoke(context)
            val target = context.target
            if (metadata == null || target == null) null
            else {
                val endpoint = metadata.request.destination
                val planned = context.copy(destination = endpoint,
                    target = target.copy(destination = endpoint, requestMethod = metadata.request.method))
                metadata.takeIf { classifier.classify(planned) == classified }
            }
        }, passkeyEnabled = passkeyEnabled) { action }
    }

    override fun evaluate(context: StepContext): StepPermission {
        val action = classifier.classify(context)
        action.restriction()?.let { return it }
        val target = context.target
        val kind = context.step.kind
        // B48: a tap at a point is a click on the element under it, so it takes every click branch below.
        // A drag, a key and a wait take none of the request branches: they are classified above and then
        // judged by the base policy, which hands them nothing a click could not be given.
        val clickLike = kind == StepKind.CLICK || kind == StepKind.POINT_TAP
        if ((clickLike || kind == StepKind.POINT_DRAG) && target?.editsFieldOnClick() == true &&
            (action != ClassifiedAction.EDIT || target.formMethod != null || context.capturedScriptWrite)
        ) return StepPermission.Block
        if (!clickLike && (context.capturedScriptWrite || action == ClassifiedAction.CART)) return StepPermission.Block
        if (context.capturedScriptWrite) {
            val destination = context.destination ?: return StepPermission.Block
            val captured = target ?: return StepPermission.Block
            if (action != ClassifiedAction.CART || !classifier.isCartEndpoint(destination) ||
                captured.destination != destination || captured.formMethod != null ||
                captured.requestMethod !in setOf("POST", "PUT", "PATCH") || context.page.ruleOrigin() != destination.ruleOrigin()
            ) return StepPermission.Block
            return askForCart(context, captureLiveWrite = true)
        }
        passkeyPolicies[action]?.let { return it.evaluate(context) }
        var discoverCart = false
        if (clickLike && target != null && target.formMethod == null &&
            target.requestMethod == null && target.destination == null && context.destination == null
        ) {
            expectedScriptWrite(context)?.let { endpoint ->
                // A held write must not authorize a field change before the owner approves that edit.
                if (action == ClassifiedAction.EDIT) return StepPermission.Block
                val planned = context.copy(destination = endpoint.uri,
                    target = target.copy(destination = endpoint.uri, requestMethod = endpoint.method))
                val plannedAction = classifier.classify(planned)
                plannedAction.restriction()?.let { return it }
                passkeyPolicies[plannedAction]?.let { return it.evaluate(context) }
                return if (action == ClassifiedAction.CART || plannedAction == ClassifiedAction.CART) {
                    askForCart(context, endpoint)
                } else StepPermission.Block
            }
            discoverCart = true
        }
        return if (action == ClassifiedAction.CART) askForCart(context, captureLiveWrite = discoverCart) else base.evaluate(context)
    }

    private fun askForCart(
        context: StepContext, plannedEndpoint: RequestEndpoint? = null, captureLiveWrite: Boolean = false,
    ): StepPermission {
        val target = context.target
        if (context.step.kind != StepKind.CLICK && context.step.kind != StepKind.POINT_TAP ||
            target?.previewComplete != true) return StepPermission.Block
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
            target.role == "link" && target.destination == context.destination &&
                context.destination?.let(classifier::isCartEndpoint) == true -> RequestEndpoint("GET", checkNotNull(context.destination))
            else -> plannedEndpoint
        }
        if (target.formMethod == null && expected == null && !captureLiveWrite ||
            expected?.method == "GET" && !expected.matchesGetLink(context)
        ) return StepPermission.Block
        val source = context.page.ruleOrigin() ?: return StepPermission.Block
        val destination = (expected?.uri ?: context.destination ?: target.destination)?.let {
            it.ruleOrigin() ?: return StepPermission.Block
        }
        val frame = target.frameOrigin?.let { Origin.parse(it) ?: return StepPermission.Block }
        val ancestors = target.frameAncestors.map { Origin.parse(it) ?: return StepPermission.Block }
        // As in DriveRulePolicy, only an authenticated native frame form can enter the request gate.
        if (frame != null && (target.frameReceiver == null || target.formMethod == null)) return StepPermission.Block
        for (origin in (listOfNotNull(source, frame, destination) + ancestors).distinct()) {
            val rules = inputs(origin, ActionClass.FORM_SUBMIT) ?: return StepPermission.Block
            if (rules.request.origin != origin || rules.request.action != ActionClass.FORM_SUBMIT) return StepPermission.Block
            when (engine.evaluate(rules.request, rules.site, rules.session, rules.relaxation)) {
                Decision.BLOCKED, Decision.PASSKEY -> return StepPermission.Block
                Decision.ASK_EVERY_TIME, Decision.SESSION_ONLY, Decision.ALLOW -> Unit
            }
        }
        return StepPermission.Ask(awaitRequest = target.formMethod != null || expected != null || captureLiveWrite,
            expectedWrite = expected.takeUnless { captureLiveWrite }, captureLiveWrite = captureLiveWrite)
    }
}

/** The steps that can activate the control they name. Typing and selecting only change a field, but a slider acts on any. */
private val activatingSteps = setOf(StepKind.CLICK, StepKind.POINT_TAP, StepKind.POINT_DRAG, StepKind.KEY)

private fun StepContext.activates() = target != null &&
    (step.kind in activatingSteps || target.role.equals("slider", ignoreCase = true))

/**
 * Orders and payments are the Owner's own on every entry of a Drive seat: the step ends in the hand-off, whatever the
 * host's rules, target classifier or enrolled approval key would permit. Where [reviewed] is true the page review's
 * other hand-offs hold for the step's target too.
 */
internal fun DrivePolicy.withOwnerActions(
    classifier: DriveClassifier = DriveClassifier(), reviewed: () -> Boolean = { false },
): DrivePolicy {
    val host = this
    return DrivePolicy { context ->
        val permission = host.evaluate(context)
        if (permission.approvable() && context.activates()) {
            classifier.ownerAction(context, permission, reviewed())?.handoff() ?: permission
        } else permission
    }
}

private fun StepPermission.approvable() = this == StepPermission.Allow || this is StepPermission.AllowRequest ||
    this is StepPermission.Ask || this is StepPermission.Passkey

private fun DriveClassifier.ownerAction(
    context: StepContext, permission: StepPermission, reviewed: Boolean,
): ClassifiedAction? {
    if (permission is StepPermission.Passkey && permission.requirement.action == ActionClass.ORDER) return ClassifiedAction.ORDER
    val kept = context.target?.unproved?.cleared == false || context.target?.reached?.unproved?.cleared == false
    return classify(context).takeIf { reviewed || kept || it == ClassifiedAction.ORDER || it == ClassifiedAction.PAYMENT }
}
