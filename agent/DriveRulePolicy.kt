// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.approval.ApprovalSummary
import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PasskeyRequirement
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation
import org.lemma.browser.rules.SignedSiteGrant
import org.lemma.browser.securefill.SecureFill
import java.util.Locale

data class DriveRuleInputs(
    val request: RuleRequest,
    val site: ScopedRule? = null,
    val session: ScopedRule? = null,
    val relaxation: SignedRelaxation? = null,
    val approvedInSetup: Boolean = false,
    val grants: List<SignedSiteGrant> = emptyList(),
    val revokedGrantIds: Set<String> = emptySet(),
)

/** Public review details and the exact planned transport, from the host's trusted step data. */
class DriveApprovalMetadata(val details: ApprovalDetails, val request: ApprovalRequest)

/** In-process capability that policy decorators may forward or deny. It never permits an ordinary step. */
internal class SecureFillPermission(val policy: DriveRulePolicy, val readPermission: StepPermission? = null) : StepPermission

/** The rule engine supplies policy. The host supplies its authenticated phone/session context and classifier. */
class DriveRulePolicy private constructor(
    private val engine: RuleEngine,
    private val inputs: (Origin, ActionClass) -> DriveRuleInputs?,
    private val expectedScriptWrite: (StepContext) -> RequestEndpoint?,
    private val approvalMetadata: ((StepContext) -> DriveApprovalMetadata?)?,
    private val passkeyEnabled: Boolean,
    private val classifyTarget: (StepTarget) -> ActionClass?,
    internal val secureFill: SecureFill?,
    private val profileForTab: (String) -> DriveTabBinding? = { null },
    private val livePersonalRead: (DriveTabBinding, Origin) -> Boolean = { _, _ -> false },
    private val readNeeded: (DriveTabBinding, Origin) -> Unit = { _, _ -> },
) : DrivePolicy {
    constructor(
        engine: RuleEngine,
        inputs: (Origin, ActionClass) -> DriveRuleInputs?,
        expectedScriptWrite: (StepContext) -> RequestEndpoint? = { null },
        approvalMetadata: ((StepContext) -> DriveApprovalMetadata?)?,
        passkeyEnabled: Boolean = false,
        classifyTarget: (StepTarget) -> ActionClass?,
    ) : this(engine, inputs, expectedScriptWrite, approvalMetadata, passkeyEnabled, classifyTarget, null)

    constructor(
        engine: RuleEngine,
        inputs: (Origin, ActionClass) -> DriveRuleInputs?,
        expectedScriptWrite: (StepContext) -> RequestEndpoint? = { null },
        classifyTarget: (StepTarget) -> ActionClass?,
    ) : this(engine, inputs, expectedScriptWrite, null, false, classifyTarget, null)

    /** The Drive host installs its trusted ports before constructing the seat. */
    fun withSecureFill(fill: SecureFill): DriveRulePolicy =
        DriveRulePolicy(engine, inputs, expectedScriptWrite, approvalMetadata, passkeyEnabled, classifyTarget, fill,
            profileForTab, livePersonalRead, readNeeded)

    /**
     * Live authenticated host callback, not a profile-switch capability or a remembered B50
     * approval. The same site-specific check runs for every attempted Personal step.
     */
    fun withPersonalReadGate(
        currentProfile: (String) -> DriveTabBinding?,
        allowsRead: (DriveTabBinding, Origin) -> Boolean,
        onReadNeeded: (DriveTabBinding, Origin) -> Unit = { _, _ -> },
    ): DriveRulePolicy = DriveRulePolicy(engine, inputs, expectedScriptWrite, approvalMetadata,
        passkeyEnabled, classifyTarget, secureFill, currentProfile, allowsRead, onReadNeeded)

    internal data class SecureRule(val request: RuleRequest, val requirement: PasskeyRequirement)

    internal fun secureRule(context: StepContext, summary: ByteArray): SecureRule? {
        val step = context.step as? DriveStep.SecureFill ?: return null
        if (secureFill == null || context.target?.ref != step.target || !context.target.sensitive ||
            context.destination != null || context.target.type.isBlank() || context.target.role.isBlank() ||
            !context.target.previewComplete
        ) return null
        val origin = context.page.httpsDriveOrigin() ?: return null
        if (context.target.destination?.let { it.httpsDriveOrigin() != origin } == true ||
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
        val personal = profileForTab(context.tabId)?.takeIf { it.profile == DriveTabProfile.PERSONAL }
        if (personal != null) {
            val site = context.page.httpsDriveOrigin() ?: return StepPermission.Block
            val frame = context.target?.frameOrigin?.let(Origin::parse)
                ?: context.frameOrigin?.let(Origin::parse)
            val otherSite = context.target?.frameOrigin ?: context.frameOrigin
            if (otherSite != null && frame == null) return StepPermission.Block
            val sites = listOfNotNull(site, frame).distinct()
            val missing = sites.firstOrNull { !livePersonalRead(personal, it) }
            if (missing != null) {
                if (context.step == DriveStep.ReadMap) readNeeded(personal, missing)
                return StepPermission.Block
            }
        }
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
        // B48: every step kind is named here. A point step on an element is classified, site-listed, approved
        // and request-gated as the ref step on that element would be (CLICK); it never falls to NAVIGATE.
        val action = veto ?: when (context.step.kind) {
            StepKind.TYPE, StepKind.SELECT, StepKind.CHECK, StepKind.TYPE_FOCUSED -> ActionClass.FIELD_EDIT
            StepKind.DOWNLOAD -> if (target?.downloadTarget == true && classified == ActionClass.DOWNLOAD) {
                ActionClass.DOWNLOAD
            } else return StepPermission.Block
            StepKind.SCROLL, StepKind.READ_MAP, StepKind.POINT_SCROLL, StepKind.WAIT -> ActionClass.READ
            StepKind.CLICK, StepKind.POINT_TAP -> {
                if (target == null || classified == null) return StepPermission.Block
                when {
                    !target.previewComplete -> return StepPermission.Block
                    target.formMethod != null -> ActionClass.FORM_SUBMIT
                    target.destination != null && classified == ActionClass.READ -> ActionClass.NAVIGATE
                    else -> classified
                }
            }
            // A drag moves something already on the page. It cannot submit or navigate, so it is a field edit on
            // a range or checkbox-like control and a read otherwise.
            StepKind.POINT_DRAG -> {
                if (target == null || classified == null || !target.previewComplete) return StepPermission.Block
                if (classified == ActionClass.FIELD_EDIT) ActionClass.FIELD_EDIT else ActionClass.READ
            }
            // A key acts on the verified recipient. Enter in a form is that form's submit; Enter on a link is a
            // navigation; anything else is a read-class UI action. No recipient, no key.
            StepKind.KEY -> {
                if (target == null || classified == null || !target.previewComplete) return StepPermission.Block
                val key = (context.step as? DriveStep.Key)?.key
                when {
                    target.formMethod != null && (key == DriveKey.ENTER ||
                        key == DriveKey.SPACE && target.role.equals("button", ignoreCase = true)) -> ActionClass.FORM_SUBMIT
                    target.destination != null && key == DriveKey.ENTER && classified == ActionClass.READ -> ActionClass.NAVIGATE
                    classified == ActionClass.FIELD_EDIT && key == DriveKey.SPACE -> ActionClass.FIELD_EDIT
                    else -> ActionClass.READ
                }
            }
            else -> ActionClass.NAVIGATE
        }
        val manualOrder = action == ActionClass.ORDER &&
            (!passkeyEnabled || approvalMetadata == null || context.step.clickTargetRef(target) == null)
        if (manualOrder || action in setOf(ActionClass.PAYMENT, ActionClass.SENSITIVE_INPUT, ActionClass.SIGN_IN)) {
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
        val source = context.page.httpsDriveOrigin() ?: return StepPermission.Block
        if (action == ActionClass.DOWNLOAD && context.destination?.let { MediaSource.mayBeDownload(it) } == true) {
            val evidence = context.mediaDownload ?: return StepPermission.Block
            val downloadOrigin = context.destination.httpsDriveOrigin() ?: return StepPermission.Block
            if (!engine.requestable(downloadOrigin)) return StepPermission.Block
            val mediaRules = rulesFor(source, ActionClass.MEDIA_SAVE) ?: return StepPermission.Block
            if (engine.evaluate(mediaRules.request, mediaRules.site, mediaRules.session, mediaRules.relaxation,
                    mediaRules.grants, mediaRules.revokedGrantIds, hasMediaLicenceHint = evidence.hasLicenceHint) != Decision.ALLOW
            ) return StepPermission.Block
        }
        if (action.requiresPasskey) return if (passkeyEnabled) evaluatePasskey(context, source, action) else StepPermission.Block
        val awaitRequest = action == ActionClass.FORM_SUBMIT
        val expected = if (awaitRequest && target?.formMethod == null) {
            expectedScriptWrite(context) ?: return StepPermission.Block
        } else null
        val destination = (expected?.uri ?: context.destination)?.let { it.httpsDriveOrigin() ?: return StepPermission.Block }
        // B48 Part E: a target in a cross-origin frame is also judged by the frame's own origin.
        val frame = target?.frameOrigin?.let { origin -> Origin.parse(origin) ?: return StepPermission.Block }
        // A held request exists only for the top document's own form; a frame's submit is not supported yet.
        if (frame != null && awaitRequest) return StepPermission.Block
        val permissions = listOfNotNull(source, frame, destination).distinct().associateWith { evaluateOrigin(it, action) }
        if (permissions.values.any { it == StepPermission.Block }) return StepPermission.Block
        val asks = permissions.mapNotNull { (origin, permission) ->
            (permission as? StepPermission.Ask)?.let { origin to it }
        }
        if (asks.isEmpty()) return if (expected == null) StepPermission.Allow else StepPermission.AllowRequest(expected)
        if (asks.any { it.second.sessionKey == null }) return StepPermission.Ask(awaitRequest = awaitRequest, expectedWrite = expected)
        return StepPermission.Ask(asks.mapNotNull { it.second.sessionKey }.joinToString("->"),
            asks.map { it.first.value }, awaitRequest, expected)
    }

    private fun evaluatePasskey(context: StepContext, source: Origin, action: ActionClass): StepPermission {
        val sourceRules = rulesFor(source, action) ?: return StepPermission.Block
        val target = context.target ?: return StepPermission.Block
        // A tap at a point that resolved to an element takes the passkey approval of the ref click on it; one that
        // resolved to nothing has no ref and stays refused.
        val clickRef = context.step.clickTargetRef(target) ?: return StepPermission.Block
        val stepId = context.approvalStepId ?: return StepPermission.Block
        val binder = context.approvalRequestBinder ?: return StepPermission.Block
        val visibleSource = context.page.screenedDriveOrigin() ?: return StepPermission.Block
        if (target.sensitive || !target.previewComplete || target.ref != clickRef ||
            context.displaySourceOrigin != visibleSource
        ) return StepPermission.Block

        val metadata = approvalMetadata?.invoke(context) ?: return StepPermission.Block
        if (metadata.details.action != action || metadata.details is ApprovalDetails.Code ||
            metadata.details == ApprovalDetails.Password
        ) return StepPermission.Block
        val planned = metadata.request
        val destination = planned.destination.httpsDriveOrigin() ?: return StepPermission.Block
        if (planned.destination.screenedDriveOrigin() == null) return StepPermission.Block
        if (destination != source && (context.displayDestinationOrigin != destination.value ||
                target.displayAddress?.httpsDriveOrigin() != destination)
        ) return StepPermission.Block
        val commitment = planned.commit(binder, nativeForm = target.formMethod != null) ?: return StepPermission.Block
        if (context.requestCommitment != null && context.requestCommitment != commitment) return StepPermission.Block
        val expected = if (target.formMethod != null) {
            if (!matchesFormRequest(context, target.formMethod, planned)) return StepPermission.Block
            null
        } else {
            if (planned.method == "GET") return StepPermission.Block
            val endpoint = RequestEndpoint(planned.method, planned.destination)
            val expectedScript = expectedScriptWrite(context)
            if (expectedScript != null && expectedScript != endpoint ||
                context.destination?.toASCIIString()?.let { it != planned.destination.toASCIIString() } == true
            ) return StepPermission.Block
            endpoint
        }
        val summary = try {
            ApprovalSummary(sourceRules.request.sessionId, stepId, context.tabId, source, clickRef,
                metadata.details, commitment)
        } catch (_: IllegalArgumentException) {
            return StepPermission.Block
        }
        val bytes = summary.bytes()
        val requirement = engine.evaluateStep(sourceRules.request, bytes, sourceRules.site, sourceRules.session,
            sourceRules.relaxation).passkey ?: return StepPermission.Block
        if (destination != source) {
            val destRules = rulesFor(destination, action) ?: return StepPermission.Block
            if (destRules.request.copy(origin = source) != sourceRules.request ||
                engine.evaluateStep(destRules.request, bytes, destRules.site, destRules.session, destRules.relaxation).passkey == null
            ) return StepPermission.Block
        }
        return StepPermission.Passkey(summary, requirement, expected)
    }

    private fun matchesFormRequest(context: StepContext, method: String, request: ApprovalRequest): Boolean {
        val expected = context.destination ?: return false
        val live = request.destination
        return request.method == method.uppercase(Locale.ROOT) && expected.httpsDriveOrigin() == live.httpsDriveOrigin() &&
            expected.rawPath.ifEmpty { "/" } == live.rawPath.ifEmpty { "/" } &&
            (request.method == "GET" || expected.rawQuery == live.rawQuery)
    }

    private fun evaluateOrigin(origin: Origin, action: ActionClass): StepPermission {
        val rules = rulesFor(origin, action) ?: return StepPermission.Block
        return when (engine.evaluate(rules.request, rules.site, rules.session, rules.relaxation)) {
            Decision.BLOCKED, Decision.PASSKEY -> StepPermission.Block
            Decision.ASK_EVERY_TIME -> StepPermission.Ask()
            Decision.SESSION_ONLY -> if (rules.approvedInSetup) StepPermission.Allow
                else StepPermission.Ask("${rules.request.sessionId}|${rules.request.policyRevision}|${origin.value}|${action.wireName}")
            Decision.ALLOW -> StepPermission.Allow
        }
    }

    private fun rulesFor(origin: Origin, action: ActionClass): DriveRuleInputs? =
        inputs(origin, action)?.takeIf { it.request.origin == origin && it.request.action == action }
}
