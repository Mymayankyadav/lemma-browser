// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.BoundDriveStep
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.ApprovalChoice
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveHandOff
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepChanges
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.approval.ApprovalAuthority
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

data class ReviewPage(val url: URI, val action: ClassifiedAction) {
    init { require(action.handoff() != null) }

    // A native page read supplies a revocable B12 origin proof.
    internal var originForAudit: (() -> String?)? = null
}

internal class IncompleteReview : IllegalStateException("The page map is too limited to finish the review check")
internal class ReviewReadUnavailable : IllegalStateException("The review needs permission to read the page")

/** Runs one guarded step at a time so a review page cannot be followed by another step in the batch. */
class ClassifiedStepRunner internal constructor(
    private val browser: DriveBrowser,
    policy: DrivePolicy,
    guard: DriveGuard,
    private val audit: DriveAudit,
    private val scheduler: DriveScheduler,
    private val review: ((StepContext) -> Boolean) -> CompletableFuture<ReviewPage?>,
    private val onState: (DriveState) -> Unit,
    private val onBlocked: (StepKind) -> Unit,
    private val prepareReferences: (List<DriveStep>, (StepContext) -> Boolean) -> CompletableFuture<Unit> =
        { _, _ -> CompletableFuture.completedFuture(Unit) },
    private val renewReference: (DriveStep) -> DriveStep? = { it },
    approvalAuthority: ApprovalAuthority? = null,
) {
    private class Batch(
        val steps: List<DriveStep>,
        val bindings: List<DriveTabBinding?>,
        val bindRenewed: ((DriveStep, DriveStep) -> Boolean)?,
    ) {
        val binding get() = bindings[outcomes.size]
        val result = CompletableFuture<List<StepResult>>()
        val outcomes = mutableListOf<StepResult>()
        val current get() = steps[outcomes.size]
        var reviewedRead: StepContext? = null
        var checking = false
        var alreadyApplied = false
        var timer: AutoCloseable? = null
        var reading: CompletableFuture<ReviewPage?>? = null
        var preparing: CompletableFuture<Unit>? = null
        /** The inner runner's result for the current step: what changed, whether it settled, and any refusal code. */
        var last: StepResult? = null
    }

    private class PaymentPause(var handoff: DriveState? = null)

    private var reviewState: DriveState? = null
    private var paymentPause: PaymentPause? = null
    private var batch: Batch? = null
    // Gecko's approval preview and tab read use the same underlying B14 authority.
    internal val stepRunner = StepRunner(browser, policy.withOwnerActions { batch != null }, guard, audit, scheduler,
        { onState(displayState(it)) }, onBlocked, approvalAuthority)
    val state: DriveState get() = displayState(stepRunner.state)

    private fun displayState(current: DriveState) =
        if (current.mode == DriveMode.STOPPED) current else paymentPause?.handoff ?: reviewState ?: current

    fun tabs() = stepRunner.tabs()
    fun decide(id: Long, choice: ApprovalChoice): Boolean = stepRunner.decide(id, choice)

    internal fun canRead(context: StepContext): Boolean =
        paymentPause == null && batch == null && stepRunner.canRead(context)

    fun giveBack(): Boolean {
        if (batch != null || paymentPause != null) return false
        val previous = reviewState
        reviewState = null
        return stepRunner.giveBack().also { if (!it) reviewState = previous }
    }

    fun pause(reason: PauseReason) {
        val priorReview = reviewState
        val priorRunnerState = stepRunner.state
        if (reason !in ownerInput) reviewState = null
        stepRunner.pause(reason)
        if (priorReview != null && reviewState == null && stepRunner.state === priorRunnerState) onState(stepRunner.state)
        batch?.takeIf { it.checking }?.let { finishReview(it, StepOutcome.PAUSED) }
    }

    fun stop() {
        paymentPause = null
        reviewState = null
        stepRunner.stop()
        batch?.takeIf { it.checking }?.let { finishReview(it, StepOutcome.PAUSED) }
    }

    internal fun pauseForNetworkPayment(revoke: () -> CompletableFuture<Unit>) {
        if (paymentPause != null || state.mode == DriveMode.STOPPED) return
        val interruption = PaymentPause()
        paymentPause = interruption
        pause(PauseReason.TAKE_OVER)
        if (state.mode == DriveMode.STOPPED) return
        val revoked = runCatching(revoke).getOrElse {
            stop()
            return
        }
        revoked.whenComplete { _, failure -> scheduler.dispatch {
            if (paymentPause !== interruption || state.mode == DriveMode.STOPPED) return@dispatch
            if (failure != null) stop()
            else {
                val payment = checkNotNull(ClassifiedAction.PAYMENT.handoff())
                interruption.handoff = DriveState(DriveMode.YOUR_TURN,
                    handOff = DriveHandOff(payment.prompt, payment.explanation, null))
                onState(state)
            }
        } }
    }

    internal fun canResumeNetworkPayment(): Boolean = paymentPause?.handoff != null &&
        state.mode == DriveMode.YOUR_TURN && batch == null && browser.isAvailable()

    internal fun resumeNetworkPayment(): Boolean {
        if (!canResumeNetworkPayment()) return false
        val previous = paymentPause
        paymentPause = null
        return giveBack().also { if (!it) paymentPause = previous }
    }

    fun run(steps: List<DriveStep>): CompletableFuture<List<StepResult>> = runInternal(steps, steps.map { null })
    fun runBound(steps: List<BoundDriveStep>): CompletableFuture<List<StepResult>> =
        runInternal(steps.map { it.step }, steps.map { it.binding })

    internal fun hasPendingWork() = batch != null || stepRunner.hasPendingWork()

    /** Ordinary seat commands opt into review by supplying a command-scoped renewal fence. */
    internal fun runCommand(
        steps: List<DriveStep>, bindRenewed: ((DriveStep, DriveStep) -> Boolean)? = null,
    ): CompletableFuture<List<StepResult>> = when {
        batch != null -> busy()
        bindRenewed == null -> stepRunner.run(steps)
        stepRunner.hasPendingWork() -> busy()
        else -> runInternal(steps, steps.map { null }, bindRenewed)
    }

    internal fun runBoundCommand(
        steps: List<BoundDriveStep>, bindRenewed: ((DriveStep, DriveStep) -> Boolean)? = null,
    ): CompletableFuture<List<StepResult>> = when {
        batch != null -> busy()
        bindRenewed == null -> stepRunner.runBound(steps)
        stepRunner.hasPendingWork() -> busy()
        else -> runInternal(steps.map { it.step }, steps.map { it.binding }, bindRenewed)
    }

    private fun busy() = CompletableFuture<List<StepResult>>().apply {
        completeExceptionally(IllegalStateException("A Drive batch is already active"))
    }

    private fun runInternal(
        steps: List<DriveStep>, bindings: List<DriveTabBinding?>,
        // The standalone classified seat already trusts Kit's own reference proofs.
        bindRenewed: ((DriveStep, DriveStep) -> Boolean)? = null,
    ): CompletableFuture<List<StepResult>> {
        require(StepRunner.validBatch(steps)) { "A batch has 1 to ${StepRunner.MAX_BATCH} steps, at most one point step, and only key, type_focused and wait after it" }
        if (batch != null) return busy()
        val job = Batch(steps.toList(), bindings.toList(), bindRenewed)
        batch = job
        job.checking = true
        if (!stepRunner.bindingCurrent(job.binding)) stale(job)
        else if (state.mode != DriveMode.DRIVING || !browser.isAvailable()) finishReview(job, StepOutcome.PAUSED)
        else {
            job.timer = scheduler.after(10_000) { if (batch === job) reviewFailed(job) }
            // Only the prefix on the first tab/version can be prepared together. Count bindings
            // before skipping ref-free steps. The full batch still produces ordered step receipts.
            val binding = job.binding
            val prefix = job.steps.take(job.bindings.takeWhile { it == binding }.size)
            var capturing = true
            fun current() = capturing && batch === job && job.checking && !job.result.isDone &&
                paymentPause == null && state.mode == DriveMode.DRIVING && stepRunner.bindingCurrent(binding)
            fun allowed(context: StepContext) = current() && stepRunner.canRead(context) && current()
            val preparing = runCatching { prepareReferences(prefix, ::allowed) }.getOrElse { failure ->
                CompletableFuture<Unit>().apply { completeExceptionally(failure) }
            }
            if (batch !== job || !job.checking) {
                preparing.cancel(false)
                return job.result
            }
            job.preparing = preparing
            job.result.whenComplete { _, _ ->
                if (job.result.isCancelled) scheduler.dispatch {
                    if (batch === job && job.preparing === preparing) finishReview(job, StepOutcome.PAUSED)
                }
            }
            preparing.whenComplete { _, failure -> scheduler.dispatch {
                capturing = false
                if (batch !== job || job.preparing !== preparing) return@dispatch
                job.preparing = null
                job.timer?.close()
                if (job.result.isCancelled) finishReview(job, StepOutcome.PAUSED)
                else if (failure != null) reviewFailed(job) else beginReview(job, beforeFirstStep = true)
            } }
        }
        return job.result
    }

    private fun stale(job: Batch) {
        val pending = job.binding?.let { stepRunner.runBound(listOf(BoundDriveStep(job.current, it))) }
            ?: stepRunner.run(listOf(job.current))
        pending.whenComplete { outcomes, failure -> scheduler.dispatch {
            if (batch !== job) return@dispatch
            if (failure != null) fail(job, failure)
            else {
                job.last = outcomes.single()
                finishStep(job, outcomes.single().outcome, continueBatch = false)
            }
        } }
    }

    private fun next(job: Batch) {
        if (batch !== job) return
        job.alreadyApplied = false
        job.last = null
        if (!stepRunner.bindingCurrent(job.binding)) {
            stale(job)
            return
        }
        if (state.mode != DriveMode.DRIVING || !browser.isAvailable()) {
            finishReview(job, StepOutcome.PAUSED)
            return
        }
        val step = runCatching {
            val original = job.current
            renewReference(original)?.takeIf { renewed ->
                if (renewed === original || job.bindRenewed == null) return@takeIf true
                // Review completion can be queued across revocation. Recheck the live read
                // before transferring the host's work identity, even before the effect gate.
                val context = job.reviewedRead ?: return@takeIf false
                stepRunner.canRead(context) && batch === job && !job.result.isDone &&
                    state.mode == DriveMode.DRIVING && stepRunner.bindingCurrent(job.binding) &&
                    job.bindRenewed(original, renewed)
            }
        }.getOrNull()
        if (step == null) {
            // A reused ref with changed meaning cannot receive this batch's next input.
            stepRunner.pause(PauseReason.TAKE_OVER)
            if (recordCheck(job, null, StepOutcome.BLOCKED)) finishStep(job, StepOutcome.BLOCKED)
            return
        }
        val pending = job.binding?.let { stepRunner.runBound(listOf(BoundDriveStep(step, it))) }
            ?: stepRunner.run(listOf(step))
        pending.whenComplete { outcomes, failure -> scheduler.dispatch {
            if (batch !== job) return@dispatch
            if (failure != null) fail(job, failure)
            else {
                job.last = outcomes.single()
                val outcome = outcomes.single().outcome
                if (outcome == StepOutcome.APPLIED) {
                    beginReview(job, beforeFirstStep = false)
                } else finishStep(job, outcome)
            }
        } }
    }

    private fun beginReview(job: Batch, beforeFirstStep: Boolean) {
        job.checking = true
        job.alreadyApplied = !beforeFirstStep
        inspect(job, scheduler.nowMillis() + REVIEW_WINDOW_MS, beforeFirstStep)
    }

    private fun inspect(job: Batch, until: Long, beforeFirstStep: Boolean) {
        if (batch !== job) return
        if (beforeFirstStep && !stepRunner.bindingCurrent(job.binding)) {
            stale(job)
            return
        }
        if (state.mode != DriveMode.DRIVING || !browser.isAvailable()) {
            finishReview(job, StepOutcome.PAUSED)
            return
        }
        val remaining = until - scheduler.nowMillis()
        if (remaining <= 0) {
            reviewFailed(job)
            return
        }
        job.timer?.close()
        job.timer = scheduler.after(remaining) { if (batch === job) reviewFailed(job) }
        // A late predicate from a retired attempt cannot update a newer review's proof.
        var authorizedRead: StepContext? = null
        val reading = runCatching {
            review { context ->
                // A successful action can navigate away. Post-action review uses the new page's native policy.
                val allowed = (!beforeFirstStep || stepRunner.mayDispatchObserved()) && stepRunner.canRead(context)
                if (job.bindRenewed != null && allowed && context.step === DriveStep.ReadMap) {
                    authorizedRead = context
                }
                allowed
            }
        }.getOrElse { failure ->
            CompletableFuture<ReviewPage?>().apply { completeExceptionally(failure) }
        }
        if (batch !== job || !job.checking) {
            reading.cancel(false)
            return
        }
        job.reading = reading
        reading.whenComplete { evidence, failure -> scheduler.dispatch {
            if (batch !== job || job.reading !== reading) return@dispatch
            job.reading = null
            job.reviewedRead = if (failure == null && evidence == null) authorizedRead else null
            job.timer?.close()
            val cause = (failure as? CompletionException)?.cause ?: failure
            if (state.mode != DriveMode.DRIVING || !browser.isAvailable()) finishReview(job, StepOutcome.PAUSED)
            else if (cause is ReviewReadUnavailable && beforeFirstStep && job.current.kind in pageFreeSteps) {
                // A step with no DOM target still needs its own StepRunner policy and guard checks.
                // B48: a point step, a key and typed text act on the page, so they are NOT in this set. When the
                // page cannot be read for the review they fail closed (reviewFailed below), whatever their kind.
                job.checking = false
                next(job)
            } else if (cause is IncompleteReview || cause is ReviewReadUnavailable) reviewFailed(job)
            else if (cause != null) job.timer = scheduler.after(RETRY_MS) { inspect(job, until, beforeFirstStep) }
            else if (evidence == null && beforeFirstStep) {
                job.checking = false
                next(job)
            } else if (evidence == null) finishStep(job, StepOutcome.APPLIED)
            else {
                val handoff = checkNotNull(evidence.action.handoff())
                val outcome = StepOutcome.YOUR_TURN
                if (recordCheck(job, evidence, outcome)) {
                    try {
                        if (state.mode == DriveMode.DRIVING) {
                            reviewState = DriveState(DriveMode.YOUR_TURN,
                                handOff = DriveHandOff(handoff.prompt, handoff.explanation, null))
                            stepRunner.pause(PauseReason.TAKE_OVER)
                        }
                    } finally {
                        if (batch === job) finishReview(job, outcome, evidence.action)
                    }
                }
            }
        } }
    }

    private fun reviewFailed(job: Batch) {
        cancelReading(job)
        if (recordCheck(job, null, StepOutcome.BLOCKED)) {
            try {
                stepRunner.pause(PauseReason.TAKE_OVER)
                runCatching { onBlocked(if (job.alreadyApplied) StepKind.READ_MAP else job.current.kind) }
            } finally {
                if (batch === job) finishReview(job, StepOutcome.BLOCKED)
            }
        }
    }

    private fun recordCheck(job: Batch, evidence: ReviewPage?, outcome: StepOutcome): Boolean {
        job.checking = false
        return try {
            val step = if (job.alreadyApplied) DriveStep.ReadMap else job.current
            audit.record(DriveAuditEvent(step.kind, browser.tabs().singleOrNull { it.selected }?.id,
                evidence?.originForAudit?.invoke(), outcome, action = step.action))
            true
        } catch (failure: RuntimeException) {
            try {
                stepRunner.stop()
            } finally {
                if (batch === job) {
                    if (job.alreadyApplied) finishReview(job, StepOutcome.BLOCKED)
                    else fail(job, failure)
                }
            }
            false
        }
    }

    private fun finishReview(job: Batch, outcome: StepOutcome, action: ClassifiedAction? = null) {
        cancelReading(job)
        if (outcome == StepOutcome.PAUSED && !job.alreadyApplied && !recordCheck(job, null, outcome)) return
        // The effect has its own audit record. A later handover or failed check must never invite a retry.
        val stepOutcome = if (job.alreadyApplied) StepOutcome.APPLIED else outcome
        val code = if (action == ClassifiedAction.HUMAN_CHECK) action.wireName else null
        finishStep(job, stepOutcome, continueBatch = false, reviewCode = code)
    }

    private fun finishStep(
        job: Batch, outcome: StepOutcome, continueBatch: Boolean = outcome == StepOutcome.APPLIED, reviewCode: String? = null,
    ) {
        job.timer?.close()
        job.checking = false
        val step = job.current
        val inner = job.last?.takeIf { it.kind == step.kind }
        // A review can finish before dispatch. It belongs to the validated binding,
        // even if the Owner switched tabs while it was pending. Once dispatched,
        // preserve the inner runner's actual result (including a navigation).
        val page = if (inner != null) inner.page else job.binding ?: browser.currentTabBinding()
        // A pre-dispatch handoff has no inner step result. Preserve its reason for the caller.
        // A review hand-off after an applied step reports the step as applied with what it changed.
        job.outcomes += StepResult(step.kind, outcome, step.action,
            changed = inner?.changed?.takeIf { outcome == StepOutcome.APPLIED } ?: StepChanges(),
            settled = inner?.settled == true && outcome == StepOutcome.APPLIED,
            code = (inner?.code ?: reviewCode).takeIf { outcome != StepOutcome.APPLIED }, page = page)
        if (continueBatch && job.outcomes.size < job.steps.size) {
            job.timer = scheduler.after(0) { next(job) }
        } else {
            batch = null
            job.result.complete(job.outcomes.toList())
        }
    }

    private fun fail(job: Batch, failure: Throwable) {
        job.timer?.close()
        batch = null
        job.result.completeExceptionally(failure)
    }

    private fun cancelReading(job: Batch) {
        val preparing = job.preparing
        job.preparing = null
        preparing?.cancel(false)
        val reading = job.reading
        job.reading = null
        reading?.cancel(false)
    }

    private companion object {
        const val REVIEW_WINDOW_MS = 2500L
        const val RETRY_MS = 50L
        val ownerInput = setOf(PauseReason.TOUCH, PauseReason.KEY, PauseReason.KEYBOARD)
        val navigationSteps = setOf(StepKind.NAVIGATE, StepKind.BACK, StepKind.FORWARD, StepKind.RELOAD,
            StepKind.TAB_OPEN, StepKind.TAB_SWITCH, StepKind.TAB_CLOSE)
        /** Steps that need no readable page before they run. WAIT touches nothing. */
        val pageFreeSteps = navigationSteps + StepKind.WAIT
    }
}
