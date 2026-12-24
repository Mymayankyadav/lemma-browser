// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.agent.media.MediaSource

import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.approval.PasskeyReply
import org.lemma.browser.agent.approval.SignedApproval
import org.lemma.browser.agent.approval.VerifiedApprovalProof
import org.lemma.browser.securefill.PreparedSecureFill
import org.lemma.browser.securefill.SecureFillRun
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage

/** Serial UI-thread coordinator. Only native owner controls call the decision and lifecycle methods. */
class StepRunner(
    private val browser: DriveBrowser,
    private val policy: DrivePolicy,
    private val guard: DriveGuard,
    private val audit: DriveAudit,
    private val scheduler: DriveScheduler,
    private val onState: (DriveState) -> Unit = {},
    private val onBlocked: (StepKind) -> Unit = {},
    private val approvalAuthority: ApprovalAuthority?,
) {
    constructor(
        browser: DriveBrowser,
        policy: DrivePolicy,
        guard: DriveGuard,
        audit: DriveAudit,
        scheduler: DriveScheduler,
        onState: (DriveState) -> Unit = {},
        onBlocked: (StepKind) -> Unit = {},
    ) : this(browser, policy, guard, audit, scheduler, onState, onBlocked, null)

    companion object {
        const val MAX_TABS = 8
        const val MAX_BATCH = 5
        const val APPROVAL_TAP_GUARD_MS = 400L
        const val SECOND_TRY_DELAY_MS = 500L
        const val APPROVAL_TIMEOUT_MS = 120_000L
        internal const val APPROVAL_PREVIEW_TIMEOUT_MS = 4_000L
        private const val STEP_TIMEOUT_MS = 15_000L
        private val SENSITIVE_HANDOFF =
            StepPermission.YourTurn("Enter sensitive information yourself", "Sensitive information stays in the browser.")
        private val PASSKEY_HANDOFF =
            StepPermission.YourTurn("Finish this step yourself", "Claude is paused while you finish this step.")
        private const val HUMAN_CHECK_PROMPT = "Complete the check yourself"

        /**
         * B48 · a batch has at most one point step (`tap`, `drag`, `scroll_at`), and only `key`, `type_focused` and
         * `wait` may follow it. Every layer checks this (core's schema, the app's parser and here).
         */
        fun validBatch(steps: List<DriveStep>): Boolean {
            if (steps.size !in 1..MAX_BATCH) return false
            val first = steps.indexOfFirst { it.kind in POINT_KINDS }
            if (first < 0) return true
            return steps.count { it.kind in POINT_KINDS } == 1 &&
                steps.drop(first + 1).all { it.kind == StepKind.KEY || it.kind == StepKind.TYPE_FOCUSED || it.kind == StepKind.WAIT }
        }

        internal val POINT_KINDS = setOf(StepKind.POINT_TAP, StepKind.POINT_DRAG, StepKind.POINT_SCROLL)
    }

    private class ApprovalBinding {
        val stepId = UUID.randomUUID().toString()
        val binder = ApprovalRequestCommitment.Binder()
    }

    private class PasskeyAttempt(val offered: StepPermission.Passkey, val prompt: PasskeyPrompt) {
        var signed: SignedApproval? = null
        var started = false
        var proof: ApprovalAuthority.DispatchProof? = null
    }

    private class Batch(val steps: List<DriveStep>, val bindings: List<org.lemma.browser.agent.tabs.DriveTabBinding?>) {
        val binding get() = bindings[outcomes.size]
        var dispatchStarted = false
        val result = CompletableFuture<List<StepResult>>()
        val outcomes = mutableListOf<StepResult>()
        val step get() = steps[outcomes.size]
        var prepared: PreparedBrowserStep? = null
        var guard: GuardLease? = null
        var deadline: AutoCloseable? = null
        var offered: StepPermission.Ask? = null
        var approvalBinding: ApprovalBinding? = null
        var passkey: PasskeyAttempt? = null
        var auditApproval: VerifiedApprovalProof? = null
        var approvalRefresh = 0L
        var heldRequest: HeldRequest? = null
        var reviewedRequest: StepContext? = null
        var requiresHeldSource = false
        var awaitingReceipt = false
        var secureFill: SecureFillRun? = null
        var secureEvidence: SecureFillEvidence? = null
        var postCheckPending = false
        var postCheckPassed = false
        var appliedAndChecked = false
        var settlement = StepSettlement()
        var code: String? = null
        /** The try that sent nothing to the page, while the same step is prepared once more. */
        var unsent: UnsentTry? = null
    }

    private class UnsentTry(val context: StepContext, val approved: StepPermission)

    private val sessionApprovals = mutableSetOf<String>()
    private val securePolicy = (policy as? DriveRulePolicy)?.takeIf { it.secureFill != null }
    private var active: Batch? = null
    private var uncheckedWrite: RequestApprovalLease? = null
    private var approvalSequence = 0L
    private var redirectEpoch = 0L
    var state = DriveState(DriveMode.YOU_ARE_DRIVING)
        private set(next) {
            val previous = field.mode
            field = next
            if (next.mode != previous) browser.onDriveModeChanged(next.mode)
        }

    init {
        if (securePolicy != null) browser.enableSecureFill()
        browser.observeSecurePromptFocus { active?.secureFill?.ownsPromptFocus() == true }
        browser.observeTabBoundary { external ->
            sessionApprovals.clear()
            if (external && state.mode != DriveMode.STOPPED) {
                active?.code = "stale_tab"
                interrupt(DriveState(DriveMode.YOU_ARE_DRIVING, pauseReason = PauseReason.TAKE_OVER), StepOutcome.BLOCKED)
            }
        }
    }

    /** Trusted host signal for a paused mode-switch sheet. Never grants or releases a request. */
    fun hasPendingWork(): Boolean = active != null || uncheckedWrite != null || state.approval != null

    fun tabs(): List<DriveTab> = browser.tabs().map { it.copy(title = "") }

    internal fun readTabs(
        context: StepContext, bound: () -> Boolean, readLabel: () -> CompletableFuture<String>,
    ): CompletableFuture<List<DriveTab>> {
        val current = state
        fun permitted() = state === current && bound() && canRead(context)
        if (!permitted()) return CompletableFuture<List<DriveTab>>().apply {
            completeExceptionally(IllegalStateException("Drive cannot read the tab list"))
        }
        return readLabel().thenApply { label ->
            check(permitted()) { "The tab read is no longer authorized" }
            browser.tabs().map { tab -> tab.copy(title = if (tab.selected && tab.id == context.tabId) label else "") }
        }
    }

    internal fun canRead(context: StepContext): Boolean {
        if (active != null || state.mode != DriveMode.DRIVING || !browser.isAvailable()) return false
        return when (val permission = permission(context)) {
            StepPermission.Allow -> true
            is StepPermission.Ask -> permission.sessionKey in sessionApprovals
            else -> false
        }
    }

    /** Begin or resume only from the owner's native Give back / Start control. */
    fun giveBack(): Boolean {
        if (!browser.isAvailable() || active != null || uncheckedWrite != null || browser.needsOwnerAfterSecureFill() ||
            state.mode !in setOf(DriveMode.YOU_ARE_DRIVING, DriveMode.YOUR_TURN)
        ) return false
        publish(DriveState(DriveMode.DRIVING))
        return true
    }

    fun pause(reason: PauseReason) {
        if (state.mode == DriveMode.STOPPED || state.mode == DriveMode.YOU_ARE_DRIVING) return
        val promptTransition = reason == PauseReason.WINDOW_FOCUS || reason == PauseReason.ACTIVITY_STOP
        if (promptTransition && active?.secureFill?.ownsPromptFocus() == true) return
        if (state.mode == DriveMode.YOUR_TURN && reason in setOf(PauseReason.TOUCH, PauseReason.KEY, PauseReason.KEYBOARD)) return
        val outcome = if (state.mode == DriveMode.WAITING_FOR_YOU) StepOutcome.BLOCKED else StepOutcome.PAUSED
        val observed = if (promptTransition) PauseReason.LEFT else reason
        interrupt(DriveState(DriveMode.YOU_ARE_DRIVING, pauseReason = observed), outcome)
    }

    fun stop() {
        if (state.mode == DriveMode.STOPPED) return
        val outcome = if (state.mode == DriveMode.WAITING_FOR_YOU) StepOutcome.BLOCKED else StepOutcome.PAUSED
        interrupt(DriveState(DriveMode.STOPPED), outcome)
    }

    private fun interrupt(next: DriveState, outcome: StepOutcome) {
        // Revoke authority before any cancellation callback can re-enter the runner.
        redirectEpoch++
        state = next
        if (next.mode == DriveMode.STOPPED) {
            sessionApprovals.clear()
            val pending = uncheckedWrite
            uncheckedWrite = null
            runCatching { pending?.cancel() }
        }
        active?.let { finish(it, outcome) } ?: runCatching { browser.cancelInput() }
        if (state === next) onState(next)
    }

    fun decide(id: Long, choice: ApprovalChoice): Boolean {
        val approval = state.approval ?: return false
        val batch = active ?: return false
        if (id != approval.id) return false
        if (!bindingCurrent(batch.binding)) {
            batch.code = "stale_tab"
            interrupt(DriveState(DriveMode.YOU_ARE_DRIVING, pauseReason = PauseReason.TAKE_OVER), StepOutcome.BLOCKED)
            return false
        }
        val now = scheduler.nowMillis()
        if (now >= approval.expiresAt || !browser.isAvailable()) {
            expire(batch, approval)
            return false
        }
        if (now - approval.shownAt < APPROVAL_TAP_GUARD_MS) return false
        val remember = choice == ApprovalChoice.ALLOW_FOR_SESSION
        if (remember && !approval.allowForSession) return false
        if (choice == ApprovalChoice.BLOCK) {
            interrupt(DriveState(DriveMode.DRIVING), StepOutcome.BLOCKED)
            return true
        }
        val prepared = batch.prepared ?: return false
        val reviewed = batch.reviewedRequest
        val held = batch.heldRequest
        val reviewedSource = held?.let { heldSourceOrigin(prepared, it.sourceVisible) }
        if (remember && held != null && reviewedSource == null && prepared.context.page.driveOrigin() in approval.sessionOrigins) {
            return false
        }
        try {
            publish(DriveState(DriveMode.DRIVING))
        } catch (failure: RuntimeException) {
            if (active === batch) runCatching { interrupt(DriveState(DriveMode.YOU_ARE_DRIVING), StepOutcome.BLOCKED) }
            throw failure
        }
        if (active !== batch || batch.prepared !== prepared) return false
        val current = permission(prepared.context, batch)
        if (current !is StepPermission.Ask || current != batch.offered ||
            reviewed != null && permission(reviewed, batch) != current
        ) {
            finish(batch, StepOutcome.BLOCKED)
        } else if (held != null) {
            val lease = batch.guard as? RequestApprovalLease
            if (lease == null) finish(batch, StepOutcome.BLOCKED)
            else releaseRequest(batch, prepared, lease, held, current, remember = remember)
        } else {
            execute(batch, current, remember = remember)
        }
        return true
    }

    /** The native signing window can outlast its result. Resume only once the seat has focus again. */
    fun onBrowserAvailable() {
        val batch = active ?: return
        val prepared = batch.prepared ?: return
        val attempt = batch.passkey ?: return
        if (attempt.signed == null || attempt.started || !canReviewPasskey(batch, prepared, attempt)) return
        attempt.started = true
        attempt.prompt.finishSigning()
        execute(batch, attempt.offered)
    }

    /** Revalidate the displayed approval before native chrome rebuilds its contents. */
    fun refreshApproval(approval: DriveApproval): CompletableFuture<Boolean> =
        refreshApproval(approval, RequestApprovalLease::screenPreview)

    internal fun refreshApproval(
        approval: DriveApproval,
        screenHeld: (RequestApprovalLease) -> CompletionStage<Boolean>,
    ): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        val batch = active
        val prepared = batch?.prepared
        if (state.approval !== approval || batch == null || prepared == null) {
            result.complete(false)
            return result
        }
        val generation = ++batch.approvalRefresh
        val expiresAt = minOf(approval.expiresAt, scheduler.nowMillis() + APPROVAL_PREVIEW_TIMEOUT_MS)
        fun complete(safe: Boolean) {
            if (active !== batch || state.approval !== approval || batch.approvalRefresh != generation) {
                result.complete(false)
                return
            }
            val offered = batch.offered
            val reviewed = batch.reviewedRequest
            val approved = safe && browser.isAvailable() && offered != null &&
                scheduler.nowMillis() < expiresAt && permission(prepared.context, batch) == offered &&
                (reviewed == null || permission(reviewed, batch) == offered)
            try {
                if (!approved) expire(batch, approval)
            } finally {
                result.complete(approved)
            }
        }
        try {
            val proof = if (batch.heldRequest != null) (batch.guard as? RequestApprovalLease)?.let(screenHeld)
                else prepared.screenPresentation()
            if (proof == null) complete(false)
            else proof.deliver { safe, error -> complete(safe == true && error == null) }
        } catch (_: RuntimeException) {
            complete(false)
        }
        return result
    }

    // Keep the host lease alongside the native tab checks through review, approval and held-write release.
    private var observationCurrent: (() -> Boolean)? = null

    internal fun mayDispatchObserved() = observationCurrent?.invoke() != false

    internal fun runObserved(
        current: () -> Boolean, start: () -> CompletableFuture<List<StepResult>>,
    ): CompletableFuture<List<StepResult>> {
        check(observationCurrent == null && !hasPendingWork() && current())
        observationCurrent = current
        val batch = try {
            start()
        } catch (error: RuntimeException) {
            observationCurrent = null
            throw error
        }
        // Retire only on a real native receipt, even if the consumer cancels its own future.
        val reply = CompletableFuture<List<StepResult>>()
        batch.whenComplete { results, failure -> scheduler.dispatch {
            observationCurrent = null
            if (failure == null) reply.complete(results) else reply.completeExceptionally(failure)
        } }
        return reply
    }

    fun bindingCurrent(binding: org.lemma.browser.agent.tabs.DriveTabBinding?): Boolean =
        mayDispatchObserved() &&
            (!browser.requiresTabBinding && binding == null || binding != null && binding == browser.currentTabBinding())

    fun run(steps: List<DriveStep>): CompletableFuture<List<StepResult>> = runInternal(steps, steps.map { null })

    fun runBound(steps: List<BoundDriveStep>): CompletableFuture<List<StepResult>> =
        runInternal(steps.map { it.step }, steps.map { it.binding })

    private fun runInternal(steps: List<DriveStep>, bindings: List<org.lemma.browser.agent.tabs.DriveTabBinding?>): CompletableFuture<List<StepResult>> {
        require(validBatch(steps)) { "A batch has 1 to $MAX_BATCH steps, at most one point step, and only key, type_focused and wait after it" }
        if (active != null || uncheckedWrite != null) return CompletableFuture<List<StepResult>>().apply {
            val reason = if (active != null) "A drive batch is already active" else "A confirmed write requires a successful guard check"
            completeExceptionally(IllegalStateException(reason))
        }
        val batch = Batch(steps.toList(), bindings.toList())
        active = batch
        next(batch)
        return batch.result
    }

    private fun next(batch: Batch) {
        batch.dispatchStarted = false
        if (!bindingCurrent(batch.binding)) {
            batch.code = "stale_tab"
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        if (!canRun(batch)) {
            finishUnpreparedStep(batch, StepOutcome.PAUSED)
            return
        }
        if (browser.needsOwnerAfterSecureFill()) {
            interrupt(DriveState(DriveMode.YOUR_TURN, handOff = DriveHandOff(
                "Continue on this page yourself", "The browser opened a new page after a secure fill.", null,
            )), StepOutcome.YOUR_TURN)
            return
        }
        if (!valid(batch.step) || batch.step is DriveStep.OpenTab && browser.tabs().size >= MAX_TABS) {
            if (batch.step.kind in POINT_KINDS) batch.code = "stale_screenshot"
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        val step = batch.step
        // A second try keeps the first one's time limit.
        if (batch.unsent == null) timeout(batch)
        try {
            browser.prepare(step).deliver { prepared, error ->
                if (active !== batch || batch.step !== step) return@deliver
                if (!bindingCurrent(batch.binding)) {
                    batch.code = "stale_tab"
                    finish(batch, StepOutcome.BLOCKED)
                } else if (!canRun(batch)) {
                    finishUnpreparedStep(batch, StepOutcome.PAUSED)
                } else if (step is DriveStep.SecureFill) {
                    val configured = prepared?.context?.let(::securePolicyFor)
                    if (error == null && prepared is PreparedSecureFill && prepared.context.step === step && configured != null) {
                        batch.prepared = prepared
                        executeSecureFill(batch, prepared, configured)
                    } else handOff(null, SENSITIVE_HANDOFF)
                } else if (error != null || prepared == null || prepared.context.step !== step) {
                    batch.code = browser.takeRefusal()
                    finish(batch, StepOutcome.BLOCKED)
                } else {
                    batch.prepared = prepared
                    batch.approvalBinding = approvalAuthority?.let { ApprovalBinding() }
                    val permission = permission(prepared.context, batch)
                    val first = batch.unsent
                    if (first != null && permission != StepPermission.Block && permission !is StepPermission.YourTurn &&
                        (permission != first.approved || !needsNoAnswer(permission) || !first.context.isSameStep(prepared.context))
                    ) finish(batch, StepOutcome.FAILED)
                    else when (permission) {
                        StepPermission.Allow, is StepPermission.AllowRequest -> execute(batch, permission)
                        StepPermission.Block, is SecureFillPermission -> {
                            if (step.kind in POINT_KINDS && prepared.context.target?.frameOrigin != null) {
                                batch.code = "site_not_allowed"
                            }
                            finish(batch, StepOutcome.BLOCKED)
                        }
                        is StepPermission.Passkey -> askPasskey(batch, prepared, permission)
                        is StepPermission.Ask -> {
                            if (prepared.context.target?.formMethod != null || permission.awaitRequest ||
                                permission.sessionKey in sessionApprovals
                            ) {
                                execute(batch, permission)
                            } else {
                                askPrepared(batch, prepared, permission)
                            }
                        }
                        is StepPermission.YourTurn -> {
                            handOff(prepared.context, permission)
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            if (active === batch) finishUnpreparedStep(batch, StepOutcome.FAILED)
        }
    }

    private fun executeSecureFill(batch: Batch, prepared: PreparedSecureFill, securePolicy: DriveRulePolicy) {
        batch.deadline?.close()
        batch.deadline = null
        val operation = SecureFillRun(checkNotNull(securePolicy.secureFill), { frame ->
            securePolicyFor(prepared.context)?.takeIf { it === securePolicy }?.secureRule(prepared.context, frame)
        }, prepared, guard, scheduler,
            { canRun(batch) && batch.prepared === prepared }) result@{ outcome, evidence ->
            if (active !== batch || batch.prepared !== prepared) return@result
            batch.secureFill = null
            batch.secureEvidence = evidence
            when {
                outcome == StepOutcome.FAILED && state.mode != DriveMode.STOPPED ->
                    interrupt(DriveState(DriveMode.STOPPED), outcome)
                outcome == StepOutcome.YOUR_TURN && state.mode == DriveMode.DRIVING ->
                    handOff(prepared.context, SENSITIVE_HANDOFF)
                else -> finish(batch, outcome)
            }
        }
        batch.secureFill = operation
        operation.start()
    }

    private fun handOff(context: StepContext?, permission: StepPermission.YourTurn) {
        active?.let { batch ->
            val step = batch.step
            batch.code = when {
                permission.prompt == HUMAN_CHECK_PROMPT -> "human_check"
                permission === SENSITIVE_HANDOFF && (step.kind == StepKind.KEY || step.kind == StepKind.TYPE_FOCUSED) -> "secure_field"
                else -> null
            }
        }
        interrupt(DriveState(DriveMode.YOUR_TURN, handOff = DriveHandOff(
            permission.prompt, permission.explanation, context?.target?.forDisplay(),
        )), StepOutcome.YOUR_TURN)
    }

    private fun finishUnpreparedStep(batch: Batch, outcome: StepOutcome) {
        if (batch.step is DriveStep.SecureFill) {
            if (securePolicy != null && state.mode == DriveMode.DRIVING) handOff(null, SENSITIVE_HANDOFF)
            else finish(batch, StepOutcome.YOUR_TURN)
        } else finish(batch, outcome)
    }

    private fun valid(step: DriveStep): Boolean = when (step) {
        DriveStep.MediaInfo -> false // Media reads publish only through the guarded read API.
        is DriveStep.Type -> step.text.isNotEmpty() && step.text.length <= 300 &&
            step.text.none { it.isISOControl() }
        is DriveStep.Select -> step.target.snapshotId == step.option.snapshotId
        is DriveStep.Scroll -> step.viewports in 1..3
        is DriveStep.Navigate -> step.uri.isWebUri()
        is DriveStep.OpenTab -> step.uri.isWebUri()
        // B48 (specs/B48.md § Steps, Bounds): refused outside the bounds, at every layer.
        is DriveStep.Key -> step.repeat in 1..10
        is DriveStep.TypeFocused -> step.text.isNotEmpty() && step.text.length <= 300 &&
            step.text.none { it.isISOControl() }
        is DriveStep.Wait -> step.millis in 100L..5000L
        // A point step is also refused unless its screenshot is the seat's latest for this tab and contains its points.
        is DriveStep.PointTap -> step.count in 1..2 && browser.knowsScreenshot(step)
        is DriveStep.PointDrag -> step.from != step.to && browser.knowsScreenshot(step)
        is DriveStep.PointScroll -> step.dx in -ScreenPoint.MAX..ScreenPoint.MAX &&
            step.dy in -ScreenPoint.MAX..ScreenPoint.MAX && (step.dx != 0 || step.dy != 0) && browser.knowsScreenshot(step)
        else -> true
    }

    private fun permission(context: StepContext, batch: Batch? = null): StepPermission {
        if (batch != null && !batch.dispatchStarted && !bindingCurrent(batch.binding)) {
            batch.code = "stale_tab"
            return StepPermission.Block
        }
        val typed = context.step as? DriveStep.Type
        val typedFocused = context.step as? DriveStep.TypeFocused
        if (context.target?.sensitive == true || typed?.text?.containsCardNumber() == true ||
            typedFocused?.text?.containsCardNumber() == true
        ) {
            return SENSITIVE_HANDOFF
        }
        return try {
            val binding = batch?.approvalBinding
            val bound = if (binding == null) context else context.copy(
                approvalStepId = binding.stepId, approvalRequestBinder = binding.binder,
            )
            when (val decision = policy.evaluate(bound)) {
                is SecureFillPermission -> {
                    val read = decision.readPermission?.takeIf { context.step == DriveStep.ReadMap } ?: StepPermission.Block
                    if (read == StepPermission.Allow || read is StepPermission.Ask && read.sessionKey in sessionApprovals) {
                        browser.enableSecureFill()
                    }
                    read
                }
                else -> decision.takeIf { hasExactGetPlan(context, it) } ?: StepPermission.Block
            }
        } catch (_: RuntimeException) {
            StepPermission.Block
        }
    }

    private fun StepPermission.requestEndpoint(): RequestEndpoint? = when (this) {
        is StepPermission.AllowRequest -> expectedWrite
        is StepPermission.Ask -> expectedWrite
        is StepPermission.Passkey -> expectedWrite
        else -> null
    }

    private fun hasExactGetPlan(context: StepContext, permission: StepPermission): Boolean {
        val endpoint = permission.requestEndpoint()?.takeIf { it.method == "GET" } ?: return true
        return endpoint.matchesGetLink(context) && when (permission) {
            is StepPermission.AllowRequest -> true
            is StepPermission.Ask -> permission.awaitRequest && !permission.captureLiveWrite
            else -> false
        }
    }

    private fun securePolicyFor(context: StepContext): DriveRulePolicy? = try {
        (policy.evaluate(context) as? SecureFillPermission)?.policy?.takeIf { it.secureFill != null }
    } catch (_: RuntimeException) {
        null
    }

    private fun boundPasskey(
        batch: Batch,
        context: StepContext,
        permission: StepPermission.Passkey,
    ): Boolean {
        if (active !== batch) return false
        val target = context.target ?: return false
        val clickRef = context.step.clickTargetRef(target) ?: return false
        val summary = permission.summary
        val requiresRequest = target.formMethod != null || permission.expectedWrite != null
        val destination = (permission.expectedWrite?.uri ?: context.destination)?.httpsDriveOrigin()
        return context.step === batch.step && target.ref == clickRef && target.previewComplete &&
            summary.details !is ApprovalDetails.Code && summary.details !== ApprovalDetails.Password &&
            summary.stepId == batch.approvalBinding?.stepId && summary.tabId == context.tabId &&
            summary.element == target.ref && summary.origin == context.page.httpsDriveOrigin() &&
            context.displaySourceOrigin != null && context.displaySourceOrigin == context.page.screenedDriveOrigin() &&
            summary.matches(permission.requirement) && requiresRequest == (summary.requestCommitment != null) &&
            (!requiresRequest || summary.requestOrigin != null && summary.requestOrigin == destination) &&
            (summary.requestOrigin == null || summary.requestOrigin == summary.origin ||
                context.displayDestinationOrigin == summary.requestOrigin?.value &&
                target.displayAddress?.httpsDriveOrigin() == summary.requestOrigin) &&
            (context.requestCommitment == null || context.requestCommitment.requestOrigin == summary.requestOrigin) &&
            (context.requestCommitment == null || context.requestCommitment.hex == summary.requestCommitment?.hex)
    }

    private fun currentPasskey(
        batch: Batch,
        context: StepContext,
        offered: StepPermission.Passkey,
    ): StepPermission.Passkey? {
        val current = permission(context, batch) as? StepPermission.Passkey ?: return null
        return current.takeIf {
            current.requirement == offered.requirement && current.expectedWrite == offered.expectedWrite &&
                boundPasskey(batch, context, current)
        }
    }

    private fun askPasskey(batch: Batch, prepared: PreparedBrowserStep, offered: StepPermission.Passkey) {
        val authority = approvalAuthority
        if (authority == null || !boundPasskey(batch, prepared.context, offered)) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        try {
            prepared.screenPresentation().deliver { safe, error ->
                if (active !== batch || batch.prepared !== prepared) return@deliver
                val current = currentPasskey(batch, prepared.context, offered)
                if (safe != true || error != null || current == null || !canRun(batch) || batch.prepared !== prepared) {
                    finish(batch, StepOutcome.BLOCKED)
                    return@deliver
                }
                val prompt = PasskeyPrompt.open(current.summary, current.requirement, authority, scheduler,
                    canStartSigning = {
                        val review = batch.passkey
                        review != null && review.offered === current && canReviewPasskey(batch, prepared, review)
                    })
                if (prompt == null) finish(batch, StepOutcome.BLOCKED)
                else presentPasskey(batch, prepared, PasskeyAttempt(current, prompt))
            }
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.BLOCKED)
        }
    }

    private fun presentPasskey(batch: Batch, prepared: PreparedBrowserStep, attempt: PasskeyAttempt) {
        batch.deadline?.close()
        batch.deadline = null
        batch.passkey = attempt
        val prompt = attempt.prompt
        prompt.result.deliver { reply, error ->
            if (!ownsPasskeyReview(batch, prepared, attempt)) return@deliver
            when {
                error != null -> finish(batch, StepOutcome.BLOCKED)
                reply is PasskeyReply.Signed -> {
                    attempt.signed = reply.approval
                    onBrowserAvailable()
                }
                reply == PasskeyReply.YourTurn -> handOff(prepared.context, PASSKEY_HANDOFF)
                else -> finish(batch, StepOutcome.BLOCKED)
            }
        }
        prompt.retirement.deliver { _, _ ->
            if (ownsPasskeyReview(batch, prepared, attempt)) finish(batch, StepOutcome.BLOCKED)
        }
        try {
            publish(DriveState(DriveMode.WAITING_FOR_YOU, passkeyApproval = prompt, passkeyStep = batch.step,
                passkeyTarget = prepared.context.target))
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.BLOCKED)
        }
    }

    private fun ownsPasskeyReview(batch: Batch, prepared: PreparedBrowserStep, attempt: PasskeyAttempt): Boolean =
        active === batch && batch.prepared === prepared && batch.passkey === attempt &&
            state.mode == DriveMode.WAITING_FOR_YOU && state.passkeyApproval === attempt.prompt

    private fun canReviewPasskey(batch: Batch, prepared: PreparedBrowserStep, attempt: PasskeyAttempt): Boolean =
        ownsPasskeyReview(batch, prepared, attempt) && bindingCurrent(batch.binding) && browser.isAvailable() && ownsPasskeyReview(batch, prepared, attempt)

    private fun askPrepared(batch: Batch, prepared: PreparedBrowserStep, offered: StepPermission.Ask) {
        if (prepared.context.target == null) {
            ask(batch, prepared.context, offered)
            return
        }
        try {
            prepared.screenPresentation().deliver { safe, error ->
                if (active !== batch || batch.prepared !== prepared) return@deliver
                if (safe == true && error == null && canRun(batch) && permission(prepared.context, batch) == offered) {
                    ask(batch, prepared.context, offered)
                } else finish(batch, StepOutcome.BLOCKED)
            }
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.BLOCKED)
        }
    }

    private fun ask(batch: Batch, context: StepContext, permission: StepPermission.Ask) {
        batch.deadline?.close()
        val now = scheduler.nowMillis()
        batch.offered = permission
        val target = context.target
        val address = when {
            target != null -> target.displayAddress?.toASCIIString()
            context.destination != null -> context.displayDestinationOrigin
            else -> context.displaySourceOrigin
        }
        val origins = permission.sessionOrigins.ifEmpty { listOf(context.page.driveOrigin()) }
        val screenedOrigins = if (target == null) listOfNotNull(context.displaySourceOrigin, context.displayDestinationOrigin)
            else listOfNotNull(context.displaySourceOrigin, target.displayAddress?.screenedDriveOrigin())
        val sourceOrigin = context.page.driveOrigin()
        val sourceConfirmed = !batch.requiresHeldSource || context.displaySourceOrigin != null
        val canRemember = permission.sessionKey != null && origins.all { origin ->
            origin in screenedOrigins && (sourceConfirmed || origin != sourceOrigin)
        }
        val approval = DriveApproval(++approvalSequence, context.step.kind, target?.forDisplay(), address, canRemember,
            now, now + APPROVAL_TIMEOUT_MS, origins.takeIf { canRemember }.orEmpty(),
            (context.step as? DriveStep.Type)?.text ?: (context.step as? DriveStep.TypeFocused)?.text,
            (context.step as? DriveStep.Check)?.checked, context.step)
        batch.deadline = scheduler.after(APPROVAL_TIMEOUT_MS) { expire(batch, approval) }
        publish(DriveState(DriveMode.WAITING_FOR_YOU, approval = approval))
    }

    private fun expire(batch: Batch, approval: DriveApproval) {
        if (active !== batch || state.approval?.id != approval.id) return
        val mode = if (browser.isAvailable()) DriveMode.DRIVING else DriveMode.YOU_ARE_DRIVING
        interrupt(DriveState(mode), StepOutcome.BLOCKED)
    }

    private fun timeout(batch: Batch) {
        batch.deadline?.close()
        batch.deadline = scheduler.after(STEP_TIMEOUT_MS) {
            if (active === batch) {
                if (batch.prepared?.context?.step is DriveStep.Download && browser.hasDownloadProgress()) timeout(batch)
                else finishUnpreparedStep(batch, StepOutcome.FAILED)
            }
        }
    }

    private fun canRun(batch: Batch): Boolean =
        active === batch && !batch.awaitingReceipt && state.mode == DriveMode.DRIVING && browser.isAvailable()

    /** [prepared] lost its permission before delivery. An opener that changed meanwhile is a refusal with its own code. */
    private fun finishUnauthorized(batch: Batch, prepared: PreparedBrowserStep, outcome: StepOutcome) {
        if (active !== batch || batch.prepared !== prepared) return
        val step = prepared.context.step
        val refusal = if (step is DriveStep.OpenTab && canRun(batch) && bindingCurrent(batch.binding)) browser.openRefusal(step) else null
        if (refusal != null) batch.code = refusal
        finish(batch, if (refusal == null) outcome else StepOutcome.BLOCKED)
    }

    private fun execute(batch: Batch, approved: StepPermission, remember: Boolean = false) {
        val prepared = batch.prepared ?: return
        val passkey = batch.passkey.takeIf { approved is StepPermission.Passkey }
        val formMethod = prepared.context.target?.formMethod
        val form = formMethod != null
        val expected = approved.requestEndpoint() ?: if (passkey?.signed != null && formMethod.equals("post", ignoreCase = true)) {
            val destination = prepared.context.destination
            if (destination == null || !destination.isWebUri()) {
                finish(batch, StepOutcome.BLOCKED)
                return
            }
            RequestEndpoint("POST", URI(destination.toASCIIString().substringBefore('#')))
        } else null
        val liveCapture = (approved as? StepPermission.Ask)?.takeIf { it.captureLiveWrite }
        val requiresRequest = form || approved is StepPermission.AllowRequest ||
            approved is StepPermission.Ask && approved.awaitRequest || passkey != null && expected != null
        batch.requiresHeldSource = requiresRequest
        fun authorized(): Boolean {
            if (!batch.dispatchStarted && !mayDispatchObserved()) return false
            if (passkey != null) return passkeyAuthorized(batch, prepared, passkey)
            return approved !is StepPermission.Passkey && canRun(batch) && batch.prepared === prepared &&
                permission(prepared.context, batch) == approved
        }
        if (!authorized()) {
            finishUnauthorized(batch, prepared, StepOutcome.BLOCKED)
            return
        }
        if (batch.unsent == null) timeout(batch)
        if (requiresRequest && !form && expected == null && liveCapture == null ||
            liveCapture != null && (!requiresRequest || form || expected != null || liveCapture.sessionKey != null ||
                prepared.context.step.kind != StepKind.CLICK && prepared.context.step.kind != StepKind.POINT_TAP)
        ) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        try {
            guard.arm(prepared.context).deliver arm@{ lease, error ->
                if (!authorized()) {
                    lease?.cancel()
                    finishUnauthorized(batch, prepared, if (passkey == null) StepOutcome.PAUSED else StepOutcome.BLOCKED)
                    return@arm
                }
                if (error != null || lease == null) {
                    lease?.cancel()
                    finish(batch, StepOutcome.BLOCKED)
                    return@arm
                }
                batch.guard = lease
                if (requiresRequest) {
                    val redirectConsent = redirectEpoch
                    val redirect: (URI, URI) -> CompletionStage<GuardLease?> = { from, to ->
                        armRedirect(prepared.context.tabId, from, to, redirectConsent)
                    }
                    val binding = if (liveCapture != null) browser.holdLiveWrite(prepared, lease, redirect)
                        else browser.holdRequest(prepared, lease, expected, redirect)
                    binding.deliver binding@{ heldLease, bindingError ->
                        val binder = batch.approvalBinding?.binder.takeIf { passkey != null }
                        if (!authorized() || bindingError != null || heldLease == null ||
                            passkey != null && binder == null || !heldLease.begin(prepared.context, binder)
                        ) {
                            if (heldLease !== lease) runCatching { heldLease?.cancel() }
                            if (active === batch && batch.prepared === prepared) finish(batch, StepOutcome.BLOCKED)
                            return@binding
                        }
                        batch.guard = heldLease
                        presentAndDispatch(batch, prepared, approved, remember, heldLease, heldLease, passkey, ::authorized)
                    }
                } else presentAndDispatch(batch, prepared, approved, remember, lease, null, passkey, ::authorized)
            }
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.FAILED)
        }
    }

    private fun passkeyAuthorized(batch: Batch, prepared: PreparedBrowserStep, attempt: PasskeyAttempt): Boolean {
        val proof = attempt.proof
        fun ownsBoundary(): Boolean = if (proof == null) canReviewPasskey(batch, prepared, attempt)
            else ownsPasskeyDispatch(batch, prepared, attempt)
        if (!ownsBoundary()) return false
        val current = currentPasskey(batch, prepared.context, attempt.offered) ?: return false
        val verified = proof == null || proof.isCurrent(current.summary) {
            currentPasskey(batch, prepared.context, attempt.offered)?.requirement?.takeIf { ownsBoundary() }
        }
        return verified && ownsBoundary()
    }

    private fun ownsPasskeyDispatch(batch: Batch, prepared: PreparedBrowserStep, attempt: PasskeyAttempt): Boolean =
        canRun(batch) && active === batch && batch.prepared === prepared && batch.passkey === attempt &&
            state.mode == DriveMode.DRIVING

    private fun verifyForDispatch(batch: Batch, prepared: PreparedBrowserStep, attempt: PasskeyAttempt): Boolean {
        val approval = attempt.signed ?: return false
        val current = currentPasskey(batch, prepared.context, attempt.offered) ?: return false
        if (!canReviewPasskey(batch, prepared, attempt)) return false
        val proof = approvalAuthority?.verifyForDispatch(approval, current.summary) {
            currentPasskey(batch, prepared.context, attempt.offered)?.requirement
                ?.takeIf { canReviewPasskey(batch, prepared, attempt) }
        } ?: return false
        if (!canReviewPasskey(batch, prepared, attempt)) {
            proof.discard()
            return false
        }
        attempt.proof = proof
        return true
    }

    private fun presentAndDispatch(
        batch: Batch,
        prepared: PreparedBrowserStep,
        approved: StepPermission,
        remember: Boolean,
        lease: GuardLease,
        request: RequestApprovalLease?,
        passkey: PasskeyAttempt?,
        authorized: () -> Boolean,
    ) {
        fun proceed(target: StepTarget?) {
            if (!authorized() || target == null && approved.requestEndpoint()?.method == "GET") {
                finishUnauthorized(batch, prepared, StepOutcome.BLOCKED)
                return
            }
            try {
                if (passkey != null) {
                    if (target == null || !verifyForDispatch(batch, prepared, passkey)) {
                        finish(batch, StepOutcome.BLOCKED)
                        return
                    }
                    publish(DriveState(DriveMode.DRIVING, activeTarget = target.forDisplay()))
                    passkey.prompt.cancel()
                } else if (target != null) publish(state.copy(activeTarget = target.forDisplay()))
                if (!authorized()) {
                    finishUnauthorized(batch, prepared, StepOutcome.BLOCKED)
                    return
                }
                batch.auditApproval = passkey?.signed?.let(::VerifiedApprovalProof)
                dispatchPrepared(batch, prepared, approved, remember, lease, request, authorized)
            } catch (_: RuntimeException) {
                finish(batch, StepOutcome.FAILED)
            }
        }
        val target = prepared.context.target
        if (target == null) {
            proceed(null)
        } else {
            try {
                prepared.screenPresentation().deliver { safe, error -> proceed(target.takeIf { safe == true && error == null }) }
            } catch (_: RuntimeException) {
                proceed(null)
            }
        }
    }

    private fun armRedirect(tabId: String, from: URI, to: URI, epoch: Long): CompletionStage<GuardLease?> {
        val context = StepContext(DriveStep.Navigate(to), tabId, from, to)
        fun permitted(): Boolean {
            if (redirectEpoch != epoch || state.mode != DriveMode.DRIVING || !browser.isAvailable()) return false
            return when (val decision = permission(context)) {
                StepPermission.Allow -> true
                is StepPermission.Ask -> decision.sessionKey in sessionApprovals
                else -> false
            }
        }
        if (!permitted()) return CompletableFuture.completedFuture(null)
        val result = CompletableFuture<GuardLease?>()
        try {
            guard.arm(context).deliver { lease, error ->
                if (error == null && lease != null && permitted()) result.complete(lease)
                else {
                    runCatching { lease?.cancel() }
                    result.complete(null)
                }
            }
        } catch (_: RuntimeException) {
            result.complete(null)
        }
        return result
    }

    private fun dispatchPrepared(
        batch: Batch,
        prepared: PreparedBrowserStep,
        approved: StepPermission,
        remember: Boolean,
        lease: GuardLease,
        request: RequestApprovalLease?,
        authorized: () -> Boolean,
    ) {
        try {
            if (!bindingCurrent(batch.binding)) {
                batch.code = "stale_tab"
                finish(batch, StepOutcome.BLOCKED)
                return
            }
            batch.dispatchStarted = true
            // One screen-lock approval covers one activation. Any other permission is asked again for the new target.
            prepared.authorizeRepeat { context ->
                approved !is StepPermission.Passkey && authorized() && permission(context, batch) == approved
            }
            browser.perform(prepared, authorized).deliver effect@{ applied, failure ->
                if (active !== batch || batch.prepared !== prepared) return@effect
                val succeeded = applied == true && failure == null
                if (!succeeded) batch.code = browser.takeRefusal()
                val unsent = !succeeded && browser.takeUnsent()
                val refusal = (failure as? CompletionException)?.cause ?: failure
                val step = prepared.context.step
                if (request == null) completeGuarded(batch, prepared, lease, succeeded, approved, remember,
                    (step is DriveStep.Type || step is DriveStep.TypeFocused) && refusal is SensitiveEditorRefusal, unsent = unsent)
                else if (succeeded) awaitRequest(batch, prepared, request, approved)
                else finish(batch, StepOutcome.FAILED)
            }
        } catch (_: RuntimeException) {
            if (active === batch && batch.prepared === prepared) batch.code = browser.takeRefusal()
            finish(batch, StepOutcome.FAILED)
        }
    }

    private fun awaitRequest(
        batch: Batch,
        prepared: PreparedBrowserStep,
        lease: RequestApprovalLease,
        approved: StepPermission,
    ) {
        lease.submission.deliver { held, error ->
            if (active !== batch || batch.prepared !== prepared) return@deliver
            if (error != null || held == null || !canRun(batch)) {
                finish(batch, StepOutcome.BLOCKED)
                return@deliver
            }
            val exactGet = approved.requestEndpoint()?.method == "GET"
            val getAddress = if (exactGet) lease.screenedPendingGetAddress(held) else null
            if (exactGet && !held.containsCredentials && getAddress == null) {
                finish(batch, StepOutcome.BLOCKED)
                return@deliver
            }
            val captured = heldContext(prepared, held,
                capturedScriptWrite = approved is StepPermission.Ask && approved.captureLiveWrite, screenedGetAddress = getAddress)
            if (approved is StepPermission.Passkey) {
                if (held.containsCredentials) handOff(captured, SENSITIVE_HANDOFF)
                else releaseRequest(batch, prepared, lease, held, approved)
                return@deliver
            }
            val current = permission(captured, batch)
            when {
                current is StepPermission.YourTurn -> handOff(captured, current)
                current != approved || permission(prepared.context, batch) != approved -> finish(batch, StepOutcome.BLOCKED)
                current is StepPermission.Ask && current.sessionKey !in sessionApprovals -> {
                    batch.heldRequest = held
                    batch.reviewedRequest = captured
                    ask(batch, captured, current)
                }
                else -> releaseRequest(batch, prepared, lease, held, approved)
            }
        }
    }

    private fun heldContext(
        prepared: PreparedBrowserStep,
        held: HeldRequest,
        commitment: ApprovalRequestCommitment? = null,
        sourceOrigin: String? = heldSourceOrigin(prepared, held.sourceVisible),
        capturedScriptWrite: Boolean = false,
        screenedGetAddress: URI? = null,
    ): StepContext {
        val context = prepared.context
        val displayAddress = screenedGetAddress ?: heldDisplayAddress(context, held.displayAddress, sourceOrigin)
        return context.copy(destination = held.destination, displaySourceOrigin = sourceOrigin,
            displayDestinationOrigin = displayAddress?.screenedDriveOrigin(), target = context.target?.copy(
                destination = held.destination, requestMethod = held.method, fields = held.fields,
                sensitive = held.containsCredentials, displayAddress = displayAddress, displaySourceOrigin = sourceOrigin,
            ), requestCommitment = commitment, capturedScriptWrite = capturedScriptWrite)
    }

    private fun heldSourceOrigin(step: PreparedBrowserStep, sourceVisible: Boolean): String? =
        step.auditOrigin?.takeIf { sourceVisible && it == step.context.displaySourceOrigin }

    private fun heldDisplayAddress(context: StepContext, address: URI?, sourceOrigin: String?): URI? =
        address?.takeUnless { sourceOrigin == null && it.screenedDriveOrigin() == context.page.screenedDriveOrigin() }

    private fun releaseRequest(
        batch: Batch,
        prepared: PreparedBrowserStep,
        lease: RequestApprovalLease,
        held: HeldRequest,
        approved: StepPermission,
        remember: Boolean = false,
    ) {
        timeout(batch)
        if (!bindingCurrent(batch.binding)) {
            batch.code = "stale_tab"
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        val released = canRun(batch) && if (approved is StepPermission.Passkey) {
            releasePasskeyRequest(batch, prepared, lease, held)
        } else {
            (approved.requestEndpoint()?.method != "GET" || lease.screenedPendingGetAddress(held) != null) && lease.release(held)
        }
        if (!released) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        completeGuarded(batch, prepared, lease, applied = true, approved, remember, observeDuringCheck = held.method != "GET")
    }

    private fun releasePasskeyRequest(
        batch: Batch,
        prepared: PreparedBrowserStep,
        lease: RequestApprovalLease,
        held: HeldRequest,
    ): Boolean {
        val attempt = batch.passkey ?: return false
        val proof = attempt.proof ?: return false
        fun ownsRelease() = ownsPasskeyDispatch(batch, prepared, attempt) && batch.guard === lease &&
            mayDispatchObserved()
        fun current(): StepPermission.Passkey? {
            if (!ownsRelease() || currentPasskey(batch, prepared.context, attempt.offered) == null) return null
            val commitment = lease.approvalCommitment(held) ?: return null
            val source = heldSourceOrigin(prepared, lease.hasVisibleSource()) ?: lease.screenedPendingPostSource(held)
            val screened = heldContext(prepared, held, commitment, sourceOrigin = source)
            return currentPasskey(batch, screened, attempt.offered)
                ?.takeIf { ownsRelease() }
        }
        val reviewed = current() ?: return false
        return lease.release(held, proof, reviewed.summary) { current()?.requirement }
    }

    private fun completeGuarded(
        batch: Batch,
        prepared: PreparedBrowserStep,
        lease: GuardLease,
        applied: Boolean,
        approved: StepPermission,
        remember: Boolean,
        refusedEditor: Boolean = false,
        observeDuringCheck: Boolean = false,
        unsent: Boolean = false,
    ) {
        try {
            val checked = lease.finish()
            batch.postCheckPending = true
            // Observe while the approved write is still in flight. The receipt still waits for the guard's check.
            val observation = if (observeDuringCheck) observeSettlement(batch, prepared) else null
            checked.deliver { safe, error ->
                batch.postCheckPending = false
                if (uncheckedWrite === lease) {
                    if (safe == true && error == null) uncheckedWrite = null
                    else runCatching { lease.cancel() }
                }
                if (active !== batch || batch.prepared !== prepared) return@deliver
                batch.postCheckPassed = safe == true && error == null
                if (batch.awaitingReceipt) return@deliver
                if (error != null || safe != true) {
                    finish(batch, StepOutcome.BLOCKED)
                } else if (refusedEditor) {
                    val context = prepared.context
                    val field = context.target?.copy(name = "Sensitive field", sensitive = true,
                        fields = emptyList(), displayAddress = null, displaySourceOrigin = null)
                    handOff(context.copy(target = field), SENSITIVE_HANDOFF)
                } else if (applied) {
                    if (remember && approved is StepPermission.Ask) {
                        val request = (lease as? RequestApprovalLease)?.takeIf { batch.requiresHeldSource }
                        val includesSource = approved.sessionOrigins.isEmpty() || prepared.context.page.driveOrigin() in approved.sessionOrigins
                        if (request == null || !includesSource || heldSourceOrigin(prepared, request.hasVisibleSource()) != null) {
                            if (bindingCurrent(batch.binding)) approved.sessionKey?.let(sessionApprovals::add)
                        }
                    }
                    batch.appliedAndChecked = true
                    // B48 Part C: the one central settle hook. The input was delivered and the guard check passed;
                    // wait for the page to go quiet before reporting. It never extends authority: a stop, pause or
                    // expired deadline finishes the batch as before (an applied, checked step stays applied).
                    settle(batch, prepared, observation) {
                        try {
                            prepared.screenAuditOrigin().deliver { origin, failure ->
                                if (active === batch && batch.prepared === prepared) {
                                    finish(batch, StepOutcome.APPLIED, origin.takeIf { failure == null })
                                }
                            }
                        } catch (_: RuntimeException) {
                            if (active === batch && batch.prepared === prepared) finish(batch, StepOutcome.APPLIED)
                        }
                    }
                } else if (unsent && mayPrepareAgain(batch, approved)) {
                    prepareAgain(batch, prepared, lease, approved)
                } else {
                    finish(batch, StepOutcome.FAILED)
                }
            }
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.FAILED)
        }
    }

    private fun needsNoAnswer(permission: StepPermission) =
        permission == StepPermission.Allow || permission is StepPermission.Ask && permission.sessionKey in sessionApprovals

    /** Once for a step, and never on an answer the Owner gave for one press. */
    private fun mayPrepareAgain(batch: Batch, approved: StepPermission) =
        batch.unsent == null && canRun(batch) && needsNoAnswer(approved)

    /** Nothing reached the page. Start the same step over, with every check, as the one step the audit records. */
    private fun prepareAgain(batch: Batch, prepared: PreparedBrowserStep, lease: GuardLease, approved: StepPermission) {
        val first = UnsentTry(prepared.context, approved)
        batch.unsent = first
        batch.prepared = null
        batch.approvalBinding = null
        batch.guard = null
        batch.postCheckPassed = false
        batch.code = null
        runCatching { lease.cancel() }
        runCatching { browser.cancelInput() }
        // Let the page finish a zoom or a scroll, and queued Android input reach the state machine.
        scheduler.after(SECOND_TRY_DELAY_MS) { if (active === batch && batch.unsent === first) next(batch) }
    }

    private fun observeSettlement(batch: Batch, prepared: PreparedBrowserStep): CompletionStage<StepSettlement> =
        try {
            browser.settle(prepared) { active === batch && batch.prepared === prepared }
        } catch (_: RuntimeException) {
            CompletableFuture.completedFuture(StepSettlement())
        }

    /** Keep the browser's bounded settlement evidence for the receipt. */
    private fun settle(
        batch: Batch, prepared: PreparedBrowserStep, observation: CompletionStage<StepSettlement>?, next: () -> Unit,
    ) {
        fun owns() = active === batch && batch.prepared === prepared
        try {
            (observation ?: observeSettlement(batch, prepared)).deliver { settlement, error ->
                if (!owns()) return@deliver
                if (error == null && settlement != null) batch.settlement = settlement
                next()
            }
        } catch (_: RuntimeException) {
            if (owns()) next()
        }
    }

    private fun finish(batch: Batch, result: StepOutcome, screenedOrigin: String? = null, alreadyRevoked: Boolean = false) {
        if (active !== batch || batch.awaitingReceipt) return
        batch.secureFill?.let { operation ->
            operation.cancel()
            return
        }
        val step = batch.step
        val prepared = batch.prepared
        val lease = batch.guard
        val request = lease as? RequestApprovalLease
        val passkey = batch.passkey
        val receipt = if (result != StepOutcome.APPLIED) request?.pendingCancellationReceipt() else null
        if (receipt != null) {
            // Revoke input now. The original write may already have a response in the transport.
            batch.awaitingReceipt = true
            redirectEpoch++
            runCatching { batch.deadline?.close() }
            batch.deadline = null
            runCatching { passkey?.proof?.discard() }
            runCatching { request?.cancel() }
            runCatching { browser.cancelInput() }
            receipt.deliver { _, _ ->
                if (active === batch) {
                    batch.awaitingReceipt = false
                    finish(batch, result, alreadyRevoked = true)
                }
            }
            return
        }
        val sent = request?.submissionDelivered() == true
        val appliedAndChecked = batch.appliedAndChecked
        val postCheckPassed = batch.postCheckPassed
        // The step deadline can expire while only the optional attribution is pending.
        val completion = if (appliedAndChecked && result == StepOutcome.FAILED) StepOutcome.APPLIED else result
        val outcome = if (sent || appliedAndChecked) StepOutcome.APPLIED else completion
        val requiresHeldSource = batch.requiresHeldSource
        val auditApproval = batch.auditApproval
        batch.prepared = null
        batch.offered = null
        batch.approvalBinding = null
        batch.passkey = null
        batch.auditApproval = null
        batch.heldRequest = null
        batch.reviewedRequest = null
        batch.requiresHeldSource = false
        batch.guard = null
        batch.postCheckPassed = false
        batch.appliedAndChecked = false
        batch.unsent = null
        val deadline = batch.deadline
        batch.deadline = null
        active = null
        val secureEvidence = batch.secureEvidence
        val secure = step is DriveStep.SecureFill
        val reported = if (secure) when (outcome) {
            StepOutcome.FILLED, StepOutcome.DECLINED, StepOutcome.EXPIRED -> outcome
            else -> StepOutcome.YOUR_TURN
        } else outcome
        val audited = if (secure && outcome == StepOutcome.FAILED) outcome else reported
        val completed = completion == StepOutcome.APPLIED || secure && completion == StepOutcome.FILLED
        // Delivery is an irreversible result. A missing or denied post-check
        // ends the batch and keeps Drive paused until a pending check passes.
        if (sent && completion != StepOutcome.APPLIED && !postCheckPassed && state.mode != DriveMode.STOPPED) {
            uncheckedWrite = request
        }
        val cleared = when {
            passkey != null && state.passkeyApproval === passkey.prompt ->
                DriveState(if (browser.isAvailable()) DriveMode.DRIVING else DriveMode.YOU_ARE_DRIVING)
            state.mode != DriveMode.DRIVING -> null
            uncheckedWrite != null -> {
                redirectEpoch++
                DriveState(DriveMode.YOU_ARE_DRIVING)
            }
            state.activeTarget != null -> state.copy(activeTarget = null)
            else -> null
        }
        if (cleared != null) state = cleared
        runCatching { passkey?.proof?.discard() }
        runCatching { passkey?.prompt?.cancel() }
        val keepChecking = sent && batch.postCheckPending && state.mode != DriveMode.STOPPED
        if (!completed && !keepChecking && !alreadyRevoked) {
            runCatching { lease?.cancel() }
            runCatching { browser.cancelInput() }
        }
        runCatching { deadline?.close() }
        try {
            val origin = screenedOrigin?.takeIf {
                val current = if (requiresHeldSource) {
                    prepared?.let { step -> heldSourceOrigin(step, request?.hasVisibleSource() == true) }
                } else prepared?.auditOrigin
                it == current
            }
            val mediaSave = step is DriveStep.Download &&
                prepared?.context?.destination?.let { MediaSource.mayBeDownload(it) } == true
            audit.record(DriveAuditEvent(step.kind, prepared?.context?.tabId, origin, audited,
                if (mediaSave) "media.save" else step.action,
                secureFillEvidence = secureEvidence, approval = auditApproval, key = (step as? DriveStep.Key)?.key))
        } catch (failure: RuntimeException) {
            try {
                stop()
            } finally {
                batch.result.completeExceptionally(failure)
            }
            return
        }
        batch.secureEvidence = null
        val settlement = batch.settlement.takeIf { reported == StepOutcome.APPLIED } ?: StepSettlement()
        val refusal = batch.code.takeIf { reported != StepOutcome.APPLIED && reported != StepOutcome.FILLED }
        batch.settlement = StepSettlement()
        batch.code = null
        browser.clearStepVisuals()
        batch.outcomes.add(StepResult(step.kind, reported, step.action, settlement.changed, settlement.settled, refusal,
            browser.currentTabBinding()))
        val hasNext = completed && batch.outcomes.size < batch.steps.size
        if (hasNext) {
            active = batch
        } else {
            if (outcome == StepOutcome.BLOCKED) runCatching { onBlocked(step.kind) }
            batch.result.complete(batch.outcomes.toList())
        }
        if (cleared != null && state === cleared) {
            try {
                onState(cleared)
            } catch (failure: RuntimeException) {
                if (active === batch) runCatching { interrupt(DriveState(DriveMode.YOU_ARE_DRIVING), StepOutcome.PAUSED) }
                throw failure
            }
        }
        // Let queued Android input reach the state machine before the next action.
        if (hasNext && active === batch) scheduler.after(0) { if (active === batch) next(batch) }
    }

    private fun <T> CompletionStage<T>.deliver(receive: (T?, Throwable?) -> Unit) {
        whenComplete { value, failure -> scheduler.dispatch { receive(value, failure) } }
    }

    private fun publish(next: DriveState) {
        state = next
        if (state === next) onState(next)
    }

    private fun StepTarget.forDisplay() = copy(destination = null)
}

internal fun URI.isWebUri(): Boolean =
    (scheme == "https" || scheme == "http") && host != null && rawUserInfo == null && port <= 65535 &&
        toASCIIString().length <= 4096
