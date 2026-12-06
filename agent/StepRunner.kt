// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.securefill.PreparedSecureFill
import org.lemma.browser.securefill.SecureFillRun
import java.net.URI
import java.util.concurrent.CompletableFuture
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
) {
    companion object {
        const val MAX_TABS = 8
        const val MAX_BATCH = 5
        const val APPROVAL_TAP_GUARD_MS = 400L
        const val APPROVAL_TIMEOUT_MS = 120_000L
        private const val STEP_TIMEOUT_MS = 15_000L
    }

    private class Batch(val steps: List<DriveStep>) {
        val result = CompletableFuture<List<StepResult>>()
        val outcomes = mutableListOf<StepResult>()
        val step get() = steps[outcomes.size]
        var prepared: PreparedBrowserStep? = null
        var guard: GuardLease? = null
        var deadline: AutoCloseable? = null
        var offered: StepPermission.Ask? = null
        var heldRequest: HeldRequest? = null
        var reviewedRequest: StepContext? = null
        var secureFill: SecureFillRun? = null
        var secureEvidence: SecureFillEvidence? = null
        var postCheckPending = false
    }

    private val sessionApprovals = mutableSetOf<String>()
    private val securePolicy = (policy as? DriveRulePolicy)?.takeIf { it.secureFill != null }
    private var active: Batch? = null
    private var uncheckedWrite: RequestApprovalLease? = null
    private var approvalSequence = 0L
    private var redirectEpoch = 0L
    var state = DriveState(DriveMode.YOU_ARE_DRIVING)
        private set

    init {
        if (securePolicy != null) browser.enableSecureFill()
    }

    fun tabs(): List<DriveTab> = browser.tabs()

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
        // An SMS, passkey or password-manager prompt can obscure the activity. No input can
        // resume until the owned browser is foreground again. Stop, lock and PiP still cancel.
        if (reason == PauseReason.LEFT && active?.secureFill?.waitingForHost == true) return
        if (state.mode == DriveMode.YOUR_TURN && reason in setOf(PauseReason.TOUCH, PauseReason.KEY, PauseReason.KEYBOARD)) return
        val outcome = if (state.mode == DriveMode.WAITING_FOR_YOU) StepOutcome.BLOCKED else StepOutcome.PAUSED
        interrupt(DriveState(DriveMode.YOU_ARE_DRIVING, pauseReason = reason), outcome)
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
        val now = scheduler.nowMillis()
        if (now >= approval.expiresAt || !browser.isAvailable()) {
            expire(batch, approval)
            return false
        }
        if (now - approval.shownAt < APPROVAL_TAP_GUARD_MS) return false
        if (choice == ApprovalChoice.ALLOW_FOR_SESSION && !approval.allowForSession) return false
        if (choice == ApprovalChoice.BLOCK) {
            interrupt(DriveState(DriveMode.DRIVING), StepOutcome.BLOCKED)
            return true
        }
        try {
            publish(DriveState(DriveMode.DRIVING, activeTarget = batch.prepared?.context?.target?.forDisplay()))
        } catch (failure: RuntimeException) {
            if (active === batch) runCatching { interrupt(DriveState(DriveMode.YOU_ARE_DRIVING), StepOutcome.BLOCKED) }
            throw failure
        }
        val prepared = batch.prepared ?: return false
        val current = permission(prepared.context)
        val reviewed = batch.reviewedRequest
        val held = batch.heldRequest
        if (current !is StepPermission.Ask || current != batch.offered ||
            reviewed != null && permission(reviewed) != current
        ) {
            finish(batch, StepOutcome.BLOCKED)
        } else if (held != null) {
            val lease = batch.guard as? RequestApprovalLease
            if (lease == null) finish(batch, StepOutcome.BLOCKED)
            else releaseRequest(batch, prepared, lease, held, current, remember = choice == ApprovalChoice.ALLOW_FOR_SESSION)
        } else {
            execute(batch, current, remember = choice == ApprovalChoice.ALLOW_FOR_SESSION)
        }
        return true
    }

    fun run(steps: List<DriveStep>): CompletableFuture<List<StepResult>> {
        require(steps.size in 1..MAX_BATCH)
        if (active != null || uncheckedWrite != null) return CompletableFuture<List<StepResult>>().apply {
            val reason = if (active != null) "A drive batch is already active" else "A confirmed write requires a successful guard check"
            completeExceptionally(IllegalStateException(reason))
        }
        val batch = Batch(steps.toList())
        active = batch
        next(batch)
        return batch.result
    }

    private fun next(batch: Batch) {
        if (!canRun(batch)) {
            finish(batch, StepOutcome.PAUSED)
            return
        }
        if (browser.needsOwnerAfterSecureFill()) {
            interrupt(DriveState(DriveMode.YOUR_TURN, handOff = DriveHandOff(
                "Continue on this page yourself", "The browser opened a new page after a secure fill.", null,
            )), StepOutcome.YOUR_TURN)
            return
        }
        if (!valid(batch.step) || batch.step is DriveStep.OpenTab && browser.tabs().size >= MAX_TABS) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        val step = batch.step
        if (step is DriveStep.SecureFill && securePolicy == null) {
            finish(batch, StepOutcome.YOUR_TURN)
            return
        }
        timeout(batch)
        try {
            browser.prepare(step).deliver { prepared, error ->
                if (active !== batch || batch.step !== step) return@deliver
                if (!canRun(batch)) {
                    finish(batch, StepOutcome.PAUSED)
                } else if (error != null || prepared == null || prepared.context.step !== step) {
                    finish(batch, StepOutcome.BLOCKED)
                } else {
                    batch.prepared = prepared
                    if (step is DriveStep.SecureFill) {
                        if (prepared is PreparedSecureFill && securePolicy != null) {
                            executeSecureFill(batch, prepared, securePolicy)
                        } else finish(batch, StepOutcome.YOUR_TURN)
                        return@deliver
                    }
                    when (val permission = permission(prepared.context)) {
                        StepPermission.Allow -> execute(batch, permission)
                        StepPermission.Block -> finish(batch, StepOutcome.BLOCKED)
                        is StepPermission.Ask -> {
                            if (prepared.context.target?.formMethod != null || permission.awaitRequest ||
                                permission.sessionKey in sessionApprovals
                            ) {
                                execute(batch, permission)
                            } else {
                                ask(batch, prepared.context, permission)
                            }
                        }
                        is StepPermission.YourTurn -> {
                            handOff(prepared.context, permission)
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            if (active === batch) finish(batch, StepOutcome.FAILED)
        }
    }

    private fun executeSecureFill(batch: Batch, prepared: PreparedSecureFill, securePolicy: DriveRulePolicy) {
        batch.deadline?.close()
        batch.deadline = null
        val operation = SecureFillRun(checkNotNull(securePolicy.secureFill), securePolicy, prepared, guard, scheduler,
            { canRun(batch) && batch.prepared === prepared }) result@{ outcome, evidence ->
            if (active !== batch || batch.prepared !== prepared) return@result
            batch.secureEvidence = evidence
            if (outcome == StepOutcome.YOUR_TURN) handOff(prepared.context, StepPermission.YourTurn(
                "Enter sensitive information yourself", "Sensitive information stays in the browser.",
            )) else finish(batch, outcome)
        }
        batch.secureFill = operation
        operation.start()
    }

    private fun handOff(context: StepContext, permission: StepPermission.YourTurn) {
        interrupt(DriveState(DriveMode.YOUR_TURN, handOff = DriveHandOff(
            permission.prompt, permission.explanation, context.target?.forDisplay(),
        )), StepOutcome.YOUR_TURN)
    }

    private fun valid(step: DriveStep): Boolean = when (step) {
        is DriveStep.Type -> step.text.isNotEmpty() && step.text.length <= 300 &&
            step.text.none { it.isISOControl() }
        is DriveStep.Select -> step.target.snapshotId == step.option.snapshotId
        is DriveStep.Scroll -> step.viewports in 1..3
        is DriveStep.Navigate -> step.uri.isWebUri()
        is DriveStep.OpenTab -> step.uri.isWebUri()
        else -> true
    }

    private fun permission(context: StepContext): StepPermission {
        if (context.target?.sensitive == true) return StepPermission.YourTurn(
            "Enter sensitive information yourself", "Sensitive information stays in the browser.",
        )
        return try {
            policy.evaluate(context)
        } catch (_: RuntimeException) {
            StepPermission.Block
        }
    }

    private fun ask(batch: Batch, context: StepContext, permission: StepPermission.Ask) {
        batch.deadline?.close()
        val now = scheduler.nowMillis()
        batch.offered = permission
        val target = context.target
        val address = if (target == null) (context.destination ?: context.page).driveOrigin()
            else target.displayAddress?.toASCIIString()
        val origins = permission.sessionOrigins.ifEmpty { listOf(context.page.driveOrigin()) }
        val screenedOrigins = listOfNotNull(target?.displaySourceOrigin, target?.displayAddress?.driveOrigin())
        val canRemember = permission.sessionKey != null && (target == null || origins.all { it in screenedOrigins })
        val approval = DriveApproval(++approvalSequence, context.step.kind, target?.forDisplay(), address, canRemember,
            now, now + APPROVAL_TIMEOUT_MS, origins.takeIf { canRemember }.orEmpty(),
            (context.step as? DriveStep.Type)?.text, (context.step as? DriveStep.Check)?.checked)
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
            if (active === batch) finish(batch, StepOutcome.FAILED)
        }
    }

    private fun canRun(batch: Batch): Boolean =
        active === batch && state.mode == DriveMode.DRIVING && browser.isAvailable()

    private fun execute(batch: Batch, approved: StepPermission, remember: Boolean = false) {
        val prepared = batch.prepared ?: return
        fun authorized() = canRun(batch) && batch.prepared === prepared && permission(prepared.context) == approved
        if (!authorized()) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        val target = prepared.context.target?.forDisplay()
        if (state.activeTarget != target) publish(state.copy(activeTarget = target))
        timeout(batch)
        val form = prepared.context.target?.formMethod != null
        val requiresRequest = form || approved is StepPermission.Ask && approved.awaitRequest
        val expected = (approved as? StepPermission.Ask)?.expectedWrite
        if (requiresRequest && !form && expected == null) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        try {
            guard.arm(prepared.context).deliver arm@{ lease, error ->
                if (!authorized()) {
                    lease?.cancel()
                    if (active === batch && batch.prepared === prepared) finish(batch, StepOutcome.PAUSED)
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
                    browser.holdRequest(prepared, lease, expected) { from, to ->
                        armRedirect(prepared.context.tabId, from, to, redirectConsent)
                    }.deliver binding@{ heldLease, bindingError ->
                        if (!authorized() || bindingError != null || heldLease == null || !heldLease.begin(prepared.context)) {
                            if (heldLease !== lease) runCatching { heldLease?.cancel() }
                            if (active === batch && batch.prepared === prepared) finish(batch, StepOutcome.BLOCKED)
                            return@binding
                        }
                        batch.guard = heldLease
                        dispatchPrepared(batch, prepared, approved, remember, heldLease, heldLease, ::authorized)
                    }
                } else dispatchPrepared(batch, prepared, approved, remember, lease, null, ::authorized)
            }
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.FAILED)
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
            browser.perform(prepared, authorized).deliver effect@{ applied, failure ->
                if (active !== batch || batch.prepared !== prepared) return@effect
                val succeeded = applied == true && failure == null
                if (request == null) completeGuarded(batch, prepared, lease, succeeded, approved, remember)
                else if (succeeded) awaitRequest(batch, prepared, request, approved)
                else finish(batch, StepOutcome.FAILED)
            }
        } catch (_: RuntimeException) {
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
            val captured = prepared.context.copy(destination = held.destination, target = prepared.context.target?.copy(
                destination = held.destination, requestMethod = held.method,
                fields = held.fields, sensitive = held.containsCredentials, displayAddress = held.displayAddress,
            ))
            val current = permission(captured)
            when {
                current is StepPermission.YourTurn -> handOff(captured, current)
                current != approved || permission(prepared.context) != approved -> finish(batch, StepOutcome.BLOCKED)
                current is StepPermission.Ask && current.sessionKey !in sessionApprovals -> {
                    batch.heldRequest = held
                    batch.reviewedRequest = captured
                    ask(batch, captured, current)
                }
                else -> releaseRequest(batch, prepared, lease, held, approved)
            }
        }
    }

    private fun releaseRequest(
        batch: Batch,
        prepared: PreparedBrowserStep,
        lease: RequestApprovalLease,
        held: HeldRequest,
        approved: StepPermission,
        remember: Boolean = false,
    ) {
        timeout(batch)
        if (!canRun(batch) || !lease.release(held)) {
            finish(batch, StepOutcome.BLOCKED)
            return
        }
        completeGuarded(batch, prepared, lease, applied = true, approved, remember)
    }

    private fun completeGuarded(
        batch: Batch,
        prepared: PreparedBrowserStep,
        lease: GuardLease,
        applied: Boolean,
        approved: StepPermission,
        remember: Boolean,
    ) {
        try {
            val checked = lease.finish()
            batch.postCheckPending = true
            checked.deliver { safe, error ->
                batch.postCheckPending = false
                if (uncheckedWrite === lease) {
                    if (safe == true && error == null) uncheckedWrite = null
                    else runCatching { lease.cancel() }
                }
                if (active !== batch || batch.prepared !== prepared) return@deliver
                if (error != null || safe != true) {
                    finish(batch, StepOutcome.BLOCKED)
                } else if (applied) {
                    if (remember && approved is StepPermission.Ask) approved.sessionKey?.let(sessionApprovals::add)
                    finish(batch, StepOutcome.APPLIED)
                } else {
                    finish(batch, StepOutcome.FAILED)
                }
            }
        } catch (_: RuntimeException) {
            finish(batch, StepOutcome.FAILED)
        }
    }

    private fun finish(batch: Batch, completion: StepOutcome) {
        if (active !== batch) return
        val step = batch.step
        val context = batch.prepared?.context
        val lease = batch.guard
        val request = lease as? RequestApprovalLease
        val sent = request?.writeDelivered() == true
        val outcome = if (sent) StepOutcome.APPLIED else completion
        batch.prepared = null
        batch.offered = null
        batch.heldRequest = null
        batch.reviewedRequest = null
        batch.guard = null
        val deadline = batch.deadline
        batch.deadline = null
        active = null
        val secureRun = batch.secureFill
        val secureEvidence = batch.secureEvidence ?: secureRun?.evidence
        batch.secureFill = null
        secureRun?.cancel()
        val reported = if (step is DriveStep.SecureFill) when (outcome) {
            StepOutcome.FILLED, StepOutcome.DECLINED, StepOutcome.EXPIRED -> outcome
            else -> StepOutcome.YOUR_TURN
        } else outcome
        val completed = completion == StepOutcome.APPLIED || step is DriveStep.SecureFill && completion == StepOutcome.FILLED
        // Delivery is an irreversible result. A missing or denied post-check
        // ends the batch and keeps Drive paused until a pending check passes.
        if (sent && completion != StepOutcome.APPLIED && state.mode != DriveMode.STOPPED) uncheckedWrite = request
        val cleared = when {
            state.mode != DriveMode.DRIVING -> null
            uncheckedWrite != null -> {
                redirectEpoch++
                DriveState(DriveMode.YOU_ARE_DRIVING)
            }
            state.activeTarget != null -> state.copy(activeTarget = null)
            else -> null
        }
        if (cleared != null) state = cleared
        val keepChecking = sent && batch.postCheckPending && state.mode != DriveMode.STOPPED
        if (!completed && !keepChecking) {
            runCatching { lease?.cancel() }
            runCatching { browser.cancelInput() }
        }
        runCatching { deadline?.close() }
        try {
            val uri = context?.page
            val origin = uri?.driveOrigin()
            audit.record(DriveAuditEvent(step.kind, context?.tabId, origin, reported, step.action, secureEvidence))
        } catch (failure: RuntimeException) {
            try {
                stop()
            } finally {
                batch.result.completeExceptionally(failure)
            }
            return
        }
        batch.secureEvidence = null
        batch.outcomes.add(StepResult(step.kind, reported, step.action))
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
        onState(next)
    }

    private fun StepTarget.forDisplay() = copy(destination = null)
}

internal fun URI.isWebUri(): Boolean =
    (scheme == "https" || scheme == "http") && host != null && rawUserInfo == null && port <= 65535 &&
        toASCIIString().length <= 4096
