// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.BoundDriveStep
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.ReviewPage
import org.lemma.browser.agent.classify.ReviewPageCheck
import org.lemma.browser.agent.classify.ReviewReadUnavailable
import org.lemma.browser.agent.classify.ReviewReferences
import org.lemma.browser.agent.classify.withOwnerActions
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.rules.Origin
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.deliverRead
import org.lemma.browser.agent.payment.DrivePaymentBoundary
import org.lemma.browser.agent.payment.PaymentHandover
import org.lemma.browser.agent.payment.PaymentLink
import org.lemma.browser.agent.payment.PaymentReadProof
import org.lemma.browser.agent.payment.PaymentStatus
import org.lemma.browser.agent.payment.PaymentStepAudit
import org.lemma.browser.agent.payment.paymentBrowser
import org.lemma.browser.agent.geckoObservations
import org.lemma.browser.agent.tabs.DriveInvalidation
import org.lemma.browser.agent.tabs.DriveObservationHost
import org.lemma.browser.agent.tabs.DriveObservations
import org.lemma.browser.agent.tabs.DriveReadGate
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.core.WindowProtection
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

internal fun DriveAudit.completeMapRead(
    context: StepContext, page: MappedPage?, publication: PageMapper.ReadPublication?, reply: CompletableFuture<MappedPage>,
    paymentStatus: PaymentStatus? = null,
    /** B48: the owner of the screenshot store retains a Drive screenshot only after this audit record. */
    publish: (MappedPage) -> MappedPage = { it },
) {
    val accepted = page?.takeIf { publication != null && it.snapshotProof === publication.snapshot }
    if (accepted != null) accepted.sourceProof = publication?.sourceProof
    try {
        record(DriveAuditEvent(context.step.kind, context.tabId, accepted?.displayOrigin(context.page),
            if (accepted != null) StepOutcome.APPLIED else StepOutcome.BLOCKED))
    } catch (failure: RuntimeException) {
        page?.screenshot?.recycle()
        reply.completeExceptionally(failure)
        throw failure
    }
    if (accepted != null) {
        if (!reply.deliverRead(accepted, publish)) accepted.screenshot?.recycle()
    } else {
        page?.screenshot?.recycle()
        reply.completeExceptionally(IllegalStateException(paymentStatus?.wireValue ?: "Page map was blocked"))
    }
}

/** Owns the native browser plane. Pass a payment handover callback to enable it on a Drive-owned runtime. */
class GeckoDriveSeat @JvmOverloads constructor(
    private val activity: Activity,
    runtime: GeckoRuntime,
    extension: WebExtension,
    initialPage: URI,
    theme: LemmaColors,
    private val policy: DriveRulePolicy,
    private val guard: DriveGuard,
    private val audit: DriveAudit,
    allowsUri: (URI) -> Boolean,
    receiveDownload: (WebResponse) -> Boolean,
    onTabSession: (String, GeckoSession) -> Unit,
    approvalAuthority: ApprovalAuthority?,
    private val onStop: () -> Unit,
    paymentHandover: PaymentHandover?,
    private val taskTabsEnabled: Boolean = false,
    private val personalHandoff: ((String, GeckoSession, URI?) -> Unit)? = null,
    private val verifyPersonalScreenLock: ((String, () -> Unit) -> Unit)? = null,
) : AutoCloseable {
    constructor(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, initialPage: URI, theme: LemmaColors,
        policy: DriveRulePolicy, guard: DriveGuard, audit: DriveAudit, allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean, onTabSession: (String, GeckoSession) -> Unit, onStop: () -> Unit,
    ) : this(activity, runtime, extension, initialPage, theme, policy, guard, audit, allowsUri, receiveDownload,
        onTabSession, null, onStop, null)

    constructor(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, initialPage: URI, theme: LemmaColors,
        policy: DriveRulePolicy, guard: DriveGuard, audit: DriveAudit, allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean, onTabSession: (String, GeckoSession) -> Unit,
        approvalAuthority: ApprovalAuthority?, onStop: () -> Unit,
    ) : this(activity, runtime, extension, initialPage, theme, policy, guard, audit, allowsUri, receiveDownload,
        onTabSession, approvalAuthority, onStop, null)

    constructor(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, initialPage: URI, theme: LemmaColors,
        policy: DriveRulePolicy, guard: DriveGuard, audit: DriveAudit, allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean, onTabSession: (String, GeckoSession) -> Unit,
        onStop: () -> Unit, paymentHandover: PaymentHandover?,
    ) : this(activity, runtime, extension, initialPage, theme, policy, guard, audit, allowsUri, receiveDownload,
        onTabSession, null, onStop, paymentHandover)

    private val scheduler = AndroidDriveScheduler()
    private val gecko = DriveGeckoView(activity)
    private lateinit var runner: ClassifiedStepRunner
    private val reviewReferences = ReviewReferences()
    private class Run(var bindRenewed: ((DriveStep, DriveStep) -> Boolean)?) {
        val reply = CompletableFuture<List<StepResult>>()
        var cancelPreparation: (() -> Unit)? = null
        fun retireReferences() {
            bindRenewed = null
            val cancel = cancelPreparation
            cancelPreparation = null
            cancel?.invoke()
        }
    }
    private var running: Run? = null
    private val lifecycle = DriveLifecycle(activity, gecko,
        passkeyApproval = { if (::runner.isInitialized) runner.state.passkeyApproval else null },
        onBrowserAvailable = { if (::runner.isInitialized) runner.stepRunner.onBrowserAvailable() },
        pause = { reason ->
            if (reason in setOf(PauseReason.LEFT, PauseReason.LOCKED, PauseReason.PICTURE_IN_PICTURE)) payment?.revokeTouch()
            if (::runner.isInitialized) runner.pause(reason)
        },
    ).apply { onWindowExit = { payment?.revokeTouch() } }
    private var payment: DrivePaymentBoundary? = null
    private var paymentWatch: AutoCloseable? = null
    private val paymentAudit = PaymentStepAudit()
    private var ready = false
    private val browser = GeckoDriveBrowser(gecko, runtime, extension, lifecycle::isAvailable,
        allowsUri, receiveDownload, allowOwnedPopups = taskTabsEnabled, onTabSession = { id, session ->
            onTabSession(id, session)
            payment?.bind(session)
        }, handoffPersonal = personalHandoff)
    private var endAt = 0L
    private var started = false
    private var expiry: AutoCloseable? = null
    private var client = ""
    private var task = ""
    private class Read(
        val binding: GeckoDriveBrowser.ReadBinding, val state: DriveState, val reply: CompletableFuture<MappedPage>,
    ) {
        var lease: GuardLease? = null
        var deadline: AutoCloseable? = null
        var target: StepTarget? = null
        var page: MappedPage? = null
        var paymentProof: PaymentReadProof? = null
    }

    private var reading: Read? = null
    private var approvedFiles: ApprovedFiles? = null
    private val reads = DriveReadGate(scheduler) { reading != null || approvedFiles?.busy == true }
    private var closed = false
    private val hadKeepScreenOn = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    private val activityLog = DriveActivityLog(audit)

    val view = DriveChrome(activity, theme, scheduler, { runner.pause(PauseReason.TAKE_OVER) }, {
        if (runner.giveBack()) {
            payment?.resolve(PaymentStatus.FINISHED)
            updatePaymentWindow()
            renderState(runner.state)
        }
    }, {
        try {
            payment?.resolve(PaymentStatus.CANCELLED)
        } finally {
            runner.stop()
        }
    }, { id, choice -> runner.decide(id, choice) }, browser::crop, browser::locate, { runner.pause(it) },
        browser::locateForDisplay, { browser.refreshApproval(runner.stepRunner, it) })

    private val visibleAudit = DriveAudit { event ->
        activityLog.record(event)
    }

    private val b48Kinds = setOf(StepKind.POINT_TAP, StepKind.POINT_DRAG, StepKind.POINT_SCROLL, StepKind.KEY, StepKind.TYPE_FOCUSED)

    init {
        if (taskTabsEnabled) browser.enableTaskTabs()
        // B48 Part F: the ripple and the key label appear only after the browser has delivered the input.
        browser.onTrustedDispatch = { step, screenshot -> view.showDispatchedB48Step(step, gecko, screenshot) }
        view.setDriveActivityLog(activityLog)
        val checked = if (paymentHandover == null) browser else paymentBrowser(browser) { payment }
        val personalPolicy = if (taskTabsEnabled) policy.withPersonalReadGate(
            browser::taskTabBinding, browser::personalReadAllowed, ::personalReadNeeded,
        ) else policy
        val ownerPolicy = personalPolicy.withOwnerActions()
        val stepPolicy = if (paymentHandover == null) personalPolicy else DrivePolicy { context ->
            val decision = ownerPolicy.evaluate(context)
            // The host's existing DriveRulePolicy may have a merchant-specific payment classifier.
            if (decision is StepPermission.YourTurn && decision.prompt == "Complete the payment yourself") {
                payment?.refusePaymentRequest()
                StepPermission.Block
            } else decision
        }
        val stepAudit = DriveAudit { event ->
            visibleAudit.record(if (payment?.prompt != null && event.outcome != StepOutcome.APPLIED) {
                event.copy(outcome = StepOutcome.YOUR_TURN)
            } else event)
        }
        val review = ReviewPageCheck(DriveClassifier()).also { it.onReferences = reviewReferences::observe }
        runner = ClassifiedStepRunner(checked, stepPolicy, guard, stepAudit, scheduler,
            { canRead -> classifiedReview(review, canRead, paymentHandover != null) }, ::display, { view.showBlocked() },
            prepareReferences = { steps, canRead -> captureReferences(steps, canRead, paymentHandover != null) },
            renewReference = { original ->
                val job = running
                if (job?.bindRenewed == null || job.reply.isDone || closed) null else reviewReferences.renew(original)
            }, approvalAuthority = approvalAuthority)
        if (taskTabsEnabled) {
            configureTaskGroup({ emptyList() }, {})
            browser.onTaskPageEnded = { reason, reopen ->
                if (started && !closed && view.lineQuestions && payment?.prompt == null &&
                    runner.state.mode == DriveMode.YOU_ARE_DRIVING)
                    view.pageEnded(reason == GeckoDriveBrowser.TabEnd.CLOSED, reopen)
            }
        }
        if (paymentHandover == null) {
            view.setBrowserView(gecko)
            browser.openOwnerPage(initialPage)
            ready = true
        } else {
            NetworkGuard.paymentMonitor(activity, runtime).accept({ installed ->
                activity.runOnUiThread {
                    attachPayment(checkNotNull(installed), initialPage, paymentHandover)
                }
            }, { activity.runOnUiThread { if (!closed) runner.stop() } })
        }
    }

    private fun attachPayment(network: NetworkGuard, initialPage: URI, handover: PaymentHandover) {
        fun driving() = runner.state.mode in setOf(DriveMode.DRIVING, DriveMode.WAITING_FOR_YOU)
        try {
            val boundary = DrivePaymentBoundary(activity, gecko, scheduler, network, ::driving, {
                updatePaymentWindow()
                if (driving()) runner.pause(PauseReason.TAKE_OVER) else renderState(runner.state)
            }, runner::stop, paymentAudit, PaymentHandover { status ->
                try {
                    handover.onStatus(status)
                } catch (_: RuntimeException) {
                    runner.stop()
                }
            })
            val watch = network.observePayments(boundary::gatewayRequest, boundary::ownerGateway, runner::stop)
            if (closed || runner.state.mode == DriveMode.STOPPED) {
                watch.close()
                boundary.close()
                return
            }
            payment = boundary
            paymentWatch = watch
            view.setBrowserView(boundary.touchSurface().apply {
                addView(gecko, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            })
            browser.openOwnerPage(initialPage)
            ready = true
        } catch (_: RuntimeException) {
            runner.stop()
        }
    }

    private var observations: DriveObservations? = null

    /** Install once from the native task host. With no host, workflow waits are disabled. */
    fun bindWorkflowObservations(host: DriveObservationHost): DriveObservations {
        org.lemma.browser.core.BrowserRuntime.requireUiThread()
        check(taskTabsEnabled && !closed && runner.state.mode != DriveMode.STOPPED && observations == null)
        return geckoObservations(scheduler, host, browser, runner,
            { endAt.takeIf { !closed && started && ready && payment?.canRead() != false } }, ::read,
            { step, renew -> runBoundClassified(listOf(step), renew) }).also { observations = it }
    }

    fun showSetup(request: DriveSetupRequest, configure: (DriveSetupSelection) -> Boolean) {
        if (closed || started) return
        view.showSetup(request) start@{ selection ->
            if (!ready || !lifecycle.isAvailable() || !configure(selection)) return@start false
            client = request.client
            task = selection.task
            val duration = selection.minutes * 60_000L
            endAt = scheduler.nowMillis() + duration
            if (!runner.giveBack()) return@start false
            started = true
            expiry = scheduler.after(duration, runner::stop)
            true
        }
    }

    fun run(steps: List<DriveStep>) = runSteps(steps, null)

    fun runBound(steps: List<BoundDriveStep>) = runBoundSteps(steps, null)

    /** Explicit ACT opt-in. A replacement reference requires the host's exact-work authorization. */
    @JvmOverloads
    fun runClassified(
        steps: List<DriveStep>, bindRenewed: (DriveStep, DriveStep) -> Boolean = { _, _ -> false },
    ) = runSteps(steps, bindRenewed)

    @JvmOverloads
    fun runBoundClassified(
        steps: List<BoundDriveStep>, bindRenewed: (DriveStep, DriveStep) -> Boolean = { _, _ -> false },
    ) = runBoundSteps(steps, bindRenewed)

    private fun runSteps(steps: List<DriveStep>, bindRenewed: ((DriveStep, DriveStep) -> Boolean)?) =
        command(bindRenewed, bound = false) { protectPayment, bind ->
            runner.runCommand(if (protectPayment) steps.map(PaymentLink::forRunner) else steps, bind)
        }

    private fun runBoundSteps(steps: List<BoundDriveStep>, bindRenewed: ((DriveStep, DriveStep) -> Boolean)?) =
        command(bindRenewed, bound = true) { protectPayment, bind ->
            val batch = if (protectPayment) steps.map { it.copy(step = PaymentLink.forRunner(it.step)) } else steps
            runner.runBoundCommand(batch, bind)
        }

    private fun command(
        bindRenewed: ((DriveStep, DriveStep) -> Boolean)?,
        bound: Boolean,
        dispatch: (Boolean, ((DriveStep, DriveStep) -> Boolean)?) -> CompletableFuture<List<StepResult>>,
    ): CompletableFuture<List<StepResult>> = reads.command start@{
        if (running != null) return@start failed("A Drive batch is already active")
        fun startBatch(bind: ((DriveStep, DriveStep) -> Boolean)?): CompletableFuture<List<StepResult>> {
            val boundary = payment
            return if (boundary == null) dispatch(false, bind)
            else paymentAudit.track { dispatch(true, bind) }.thenApply { outcomes ->
                val last = outcomes.last()
                if (boundary.publishedStatus != null && last.outcome != StepOutcome.APPLIED &&
                    (!bound || last.code != "stale_tab")
                ) {
                    outcomes.dropLast(1) + last.copy(outcome = StepOutcome.YOUR_TURN)
                } else outcomes
            }
        }
        // Keep the original plain future, synchronous validation and pending-write refusal.
        if (bindRenewed == null) return@start startBatch(null)
        val job = Run(bindRenewed)
        running = job
        val bind: (DriveStep, DriveStep) -> Boolean = { original, renewed ->
            running === job && !job.reply.isDone && !closed && job.bindRenewed?.invoke(original, renewed) == true
        }
        fun retire() {
            job.retireReferences()
            if (running === job) {
                reviewReferences.clear()
                running = null
            }
        }
        val batch = try {
            startBatch(bind)
        } catch (failure: RuntimeException) {
            retire()
            throw failure
        }
        batch.deliver { outcomes, failure ->
            retire()
            if (failure == null) job.reply.complete(checkNotNull(outcomes))
            else job.reply.completeExceptionally(failure)
        }
        job.reply.whenComplete { _, _ ->
            if (job.reply.isCancelled) scheduler.dispatch {
                if (running === job) {
                    job.retireReferences()
                    runner.pause(PauseReason.TAKE_OVER)
                }
            }
        }
        job.reply
    }

    /** Native preparation is a read: every continuation retains this exact command and document. */
    private fun captureReferences(
        steps: List<DriveStep>, canRead: (StepContext) -> Boolean, paymentRequired: Boolean,
    ): CompletableFuture<Unit> {
        reviewReferences.clear()
        val job = running ?: return CompletableFuture.completedFuture(Unit)
        val binding = browser.readBinding() ?: return CompletableFuture.completedFuture(Unit)
        val boundary = payment
        var live = true
        val pending = mutableSetOf<CompletableFuture<*>>()
        fun authorized(): Boolean {
            if (!live) return false
            if (running !== job || job.bindRenewed == null || job.reply.isDone || closed ||
                runner.state.mode != DriveMode.DRIVING || browser.readBinding() != binding ||
                payment !== boundary || paymentRequired && boundary == null ||
                boundary?.canRead() == false || !canRead(binding.context)) live = false
            return live
        }
        fun <T> track(future: CompletableFuture<T>): CompletableFuture<T> {
            pending.add(future)
            future.whenComplete { _, _ -> scheduler.dispatch { pending.remove(future) } }
            if (!authorized()) future.cancel(false)
            return future
        }
        val cancel = {
            live = false
            val retired = pending.toList()
            pending.clear()
            retired.forEach { it.cancel(false) }
        }
        job.cancelPreparation = cancel
        // paymentBrowser's asynchronous allowStep must cross the same fence again before Gecko is entered.
        val native = object : DriveBrowser by browser {
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
                if (authorized()) track(browser.prepare(step)) else CompletableFuture.completedFuture(null)
        }
        val checked = if (boundary == null) native else paymentBrowser(native) { boundary.takeIf { authorized() } }
        val capture = try {
            reviewReferences.capture(steps) { step ->
                if (!authorized()) CompletableFuture.completedFuture(null)
                else {
                    val reply = track(CompletableFuture<PreparedBrowserStep?>())
                    val preparation = track(checked.prepare(step).toCompletableFuture())
                    preparation.deliver { prepared, failure ->
                        if (!reply.isDone) {
                            if (failure != null) reply.completeExceptionally(failure)
                            else reply.complete(prepared.takeIf { authorized() })
                        }
                    }
                    reply
                }
            }
        } catch (failure: RuntimeException) {
            cancel()
            if (job.cancelPreparation === cancel) job.cancelPreparation = null
            throw failure
        }
        capture.whenComplete { _, _ -> scheduler.dispatch {
            cancel()
            if (job.cancelPreparation === cancel) job.cancelPreparation = null
        } }
        return capture
    }

    /** A classified review is still a payment-protected read, including a fresh before/after proof. */
    private fun classifiedReview(
        review: ReviewPageCheck, canRead: (StepContext) -> Boolean, paymentRequired: Boolean,
    ): CompletableFuture<ReviewPage?> {
        val job = running ?: return failed("The review command has retired")
        fun current() = running === job && job.bindRenewed != null && !job.reply.isDone && !closed &&
            runner.state.mode == DriveMode.DRIVING
        if (paymentRequired && payment == null) return failed("The payment boundary is unavailable")
        val boundary = payment ?: return review.examine(browser, guard, scheduler) { current() && canRead(it) }
        val binding = browser.readBinding() ?: return failed("The review page is loading")
        val reply = CompletableFuture<ReviewPage?>()
        var pending: CompletableFuture<*>? = null
        fun authorized() = current() && payment === boundary && browser.readBinding() == binding &&
            boundary.canRead() && canRead(binding.context)
        fun refuse() { reply.completeExceptionally(ReviewReadUnavailable()) }
        fun <T> follow(future: CompletableFuture<T>, accept: (T?) -> Unit) {
            pending = future
            future.deliver { value, failure ->
                if (!reply.isDone) {
                    if (failure != null) reply.completeExceptionally(failure)
                    else try { accept(value) } catch (invalid: RuntimeException) { reply.completeExceptionally(invalid) }
                }
            }
        }
        reply.whenComplete { _, _ -> scheduler.dispatch { pending?.cancel(false) } }
        if (!authorized()) refuse()
        else try {
            follow(boundary.beginRead()) { proof ->
                if (proof == null || !authorized()) refuse()
                else follow(review.examine(browser, guard, scheduler) { context -> authorized() && canRead(context) }) { evidence ->
                    if (!authorized()) refuse()
                    else follow(proof.verify()) { verified ->
                        if (verified == true && authorized()) reply.complete(evidence) else refuse()
                    }
                }
            }
        } catch (failure: RuntimeException) { reply.completeExceptionally(failure) }
        return reply
    }

    fun read(request: PageRead = PageRead()): CompletableFuture<MappedPage> {
        val binding = browser.readBinding()
        if (payment?.prompt != null) return failed(payment?.publishedStatus?.wireValue ?: "Drive cannot read this page")
        if (binding == null || reads.busy || !runner.canRead(binding.context)) return failed("Drive cannot read this page")
        val state = runner.state
        val job = Read(binding, state, browser.readReply(binding, request) {
            // A synchronous audit callback can withdraw the read after validation.
            state === runner.state && payment?.canRead() != false && runner.canRead(binding.context)
        })
        reading = job
        job.reply.whenComplete { _, _ ->
            if (job.reply.isCancelled) scheduler.dispatch { completeRead(job, null) }
        }
        job.deadline = scheduler.after(15_000) { completeRead(job, null) }
        val boundary = payment
        if (boundary == null) armRead(job, request)
        else boundary.beginRead().deliver { proof, error ->
            if (reading === job && proof != null && error == null) {
                job.paymentProof = proof
                armRead(job, request)
            } else completeRead(job, null)
        }
        return job.reply
    }

    private fun armRead(job: Read, request: PageRead) {
        val binding = job.binding
        try {
            guard.arm(binding.context).deliver { lease, error ->
                if (reading !== job || error != null || lease == null ||
                    browser.readBinding() != binding || !runner.canRead(binding.context)
                ) {
                    runCatching { lease?.cancel() }
                    completeRead(job, null)
                } else {
                    job.lease = lease
                    if (request.scope == PageScope.ELEMENT) {
                        browser.readTarget(binding, request).deliver { target, failure ->
                            if (reading !== job || target == null || failure != null) completeRead(job, null)
                            else {
                                job.target = target
                                try {
                                    renderState(runner.state)
                                    view.afterReadOutline(target) {
                                        if (reading === job) readPage(job, request, lease)
                                    }
                                } catch (_: RuntimeException) {
                                    completeRead(job, null)
                                }
                            }
                        }
                    } else readPage(job, request, lease)
                }
            }
        } catch (_: RuntimeException) {
            completeRead(job, null)
        }
    }

    private fun readPage(job: Read, request: PageRead, lease: GuardLease) {
        browser.read(job.binding, request).deliver { page, failure ->
            if (reading !== job || job.page != null) {
                page?.screenshot?.recycle()
            } else if (failure != null || page == null) {
                page?.screenshot?.recycle()
                completeRead(job, null)
            } else {
                job.page = page
                val verified = job.paymentProof?.verify() ?: CompletableFuture.completedFuture(true)
                verified.deliver paymentCheck@{ allowed, error ->
                    if (reading !== job) return@paymentCheck
                    if (allowed != true || error != null || !authorizedRead(job)) {
                        completeRead(job, null)
                        return@paymentCheck
                    }
                    browser.validateReadAfterGuard(job.binding, page, lease) {
                        reading === job && authorizedRead(job)
                    }.deliver { publication, failure ->
                        completeRead(job, publication.takeIf { failure == null })
                    }
                }
            }
        }
    }

    private fun authorizedRead(job: Read): Boolean = !job.reply.isCancelled && job.state === runner.state && payment?.canRead() != false &&
        browser.readBinding() == job.binding && runner.canRead(job.binding.context)

    private fun completeRead(job: Read, publication: PageMapper.ReadPublication?) {
        if (reading !== job) return
        reading = null
        reads.publishing(job.reply)
        val page = job.page
        browser.watchPublication(job.reply, page)
        job.page = null
        runCatching { job.deadline?.close() }
        if (job.target != null) runCatching { renderState(runner.state) }
        val current = publication?.takeIf { it.snapshot === page?.snapshotProof && authorizedRead(job) }
        if (current == null) runCatching { job.lease?.cancel() }
        try {
            val index = activityLog.nextIndex
            visibleAudit.completeMapRead(job.binding.context, page, current, job.reply, payment?.publishedStatus) { accepted ->
                browser.publishedPage(accepted).also { published ->
                    val shot = published.visual
                    if (shot != null && current?.localPicture == true && current.snapshot === published.snapshotProof &&
                        payment?.prompt == null && !closed && activityLog.readRecorded(index, shot.tabId) &&
                        shot.tabId == job.binding.context.tabId && browser.readBinding() == job.binding &&
                        browser.currentTabBinding()?.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PERSONAL) {
                        runCatching { view.rememberPicture(index, shot.pixels) }
                    }
                }
            }
        } catch (_: RuntimeException) {
            runner.stop()
        }
    }

    private fun <T> CompletionStage<T>.deliver(receive: (T?, Throwable?) -> Unit) {
        whenComplete { value, failure -> scheduler.dispatch { receive(value, failure) } }
    }

    private fun <T> failed(message: String): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(IllegalStateException(message)) }

    fun tabBadges(): List<Pair<String, View>> = runner.tabs().map { it.id to view.tabBadge(it) }

    /** Main-thread snapshot for the Owner device before signing a task grant or decision. */
    fun taskTabState(): TaskTabState? {
        if (Looper.myLooper() != Looper.getMainLooper()) return null
        val active = taskTabsEnabled && ready && started && scheduler.nowMillis() < endAt && payment?.canRead() != false
        return currentTaskTabState(browser, closed, active, runner.state.mode) { browser.readBinding()?.context }
    }

    /** Install the enrolled device's live authority before task setup. No tool or page receives this capability. */
    fun bindApprovedFiles(authority: ApprovedFileAuthority) {
        check(Looper.myLooper() == Looper.getMainLooper() && taskTabsEnabled && !closed && !started && approvedFiles == null)
        approvedFiles = ApprovedFiles(scheduler, authority)
        browser.onFileDocumentRetired = { tab -> approvedFiles?.clear(tab) }
    }

    /** An inert pending proposal can request classification but has no assignment authority. */
    fun classifyFileProposal(proposal: ApprovedFileProposal): CompletableFuture<ApprovedFilePolicy?> {
        val port = filePort(proposal) ?: return CompletableFuture.completedFuture(null)
        return checkNotNull(approvedFiles).classify(proposal, port)
    }

    /** Consumes and wipes [bytes], including on refusal. Only the native Owner claim path may supply them. */
    fun assignApprovedFile(claim: ApprovedFileClaim, bytes: ByteArray): CompletableFuture<ApprovedFileResult> {
        val replay = Looper.myLooper() == Looper.getMainLooper() && approvedFiles?.consumed(claim) == true
        val port = if (replay) null else runCatching { filePort(claim.proposal) }.getOrNull()
        if (port == null) {
            bytes.fill(0)
            val status = if (replay) ApprovedFileStatus.UNCERTAIN else ApprovedFileStatus.FAILED
            return CompletableFuture.completedFuture(ApprovedFileResult(status))
        }
        return checkNotNull(approvedFiles).assign(claim, bytes, port)
    }

    /** Only an existing live claim can recheck an uncertain effect. This never supplies or dispatches bytes. */
    fun reconcileApprovedFile(claim: ApprovedFileClaim): CompletableFuture<ApprovedFileResult> {
        val port = runCatching { filePort(claim.proposal) }.getOrNull()
            ?: return CompletableFuture.completedFuture(ApprovedFileResult(ApprovedFileStatus.UNCERTAIN))
        return checkNotNull(approvedFiles).reconcile(claim, port)
    }

    internal val assignmentPending get() = approvedFiles?.assignmentPending == true

    private fun filePort(proposal: ApprovedFileProposal): ApprovedFilePort? {
        if (Looper.myLooper() != Looper.getMainLooper() || approvedFiles == null || reads.busy) return null
        val binding = browser.readBinding() ?: return null
        val state = runner.state
        val context = binding.context.copy(frameOrigin = proposal.frame.takeUnless { it == "top" })
        fun current(): Boolean {
            val actual = taskTabState() ?: return false
            return actual.current == proposal.tab && actual.origin == proposal.origin && state === runner.state &&
                runner.canRead(context) && browser.readBinding() == binding
        }
        if (!current()) return null
        return GeckoApprovedFilePort(browser, binding, guard, scheduler, payment, policy::allowsApprovedUpload, ::current)
    }

    fun listTabs(): CompletableFuture<List<DriveTab>> {
        if (payment?.prompt != null) return failed(payment?.publishedStatus?.wireValue ?: "Drive cannot read the tab list")
        val binding = browser.readBinding() ?: return failed("Drive cannot read the tab list")
        if (!runner.canRead(binding.context)) return failed("Drive cannot read the tab list")
        return runner.stepRunner.readTabs(binding.context, { browser.readBinding() == binding }) {
            read().thenApply { page -> page.tabLabel(binding.context.page) }
        }
    }

    fun configureTaskGroup(files: () -> List<org.lemma.browser.approvals.DriveEndFile>, openTaskChat: () -> Unit) {
        check(taskTabsEnabled)
        view.setTaskTabTitles(browser.ownerTitles)
        view.setTaskGroup(browser::tabs, browser::selectOwnerTab, browser::openOwnerPrivateTab,
            browser::closeOwnerTab, files, openTaskChat,
            switchMode = browser::switchOwnerProfile, canSwitch = { personalHandoff != null },
            openPersonal = browser::openOwnerPersonalTab,
            pendingRequest = { assignmentPending || runner.hasPendingWork() || browser.hasPendingRequests() })
    }

    fun showModeSwitch() {
        if (!taskTabsEnabled) return
        browser.currentTabBinding()?.tabRef?.let(view::showTaskProfileSwitch)
    }

    private fun personalReadNeeded(binding: DriveTabBinding, site: Origin) {
        PersonalDriveNotice.requestRead(view, browser, scheduler, binding, site, verifyPersonalScreenLock,
            active = { !closed && runner.state.mode != DriveMode.STOPPED },
            takeOver = { runner.pause(PauseReason.TAKE_OVER) })
    }

    fun setTaskTabActivity(activity: Map<String, String>) = view.setTaskTabActivity(activity)
    fun showTaskGroup() = view.showTaskGroup()
    fun setTabTray(tray: View?) = view.setTabTray(tray)

    fun onPictureInPictureModeChanged(active: Boolean) = lifecycle.onPictureInPictureModeChanged(active)

    private val merchantAllowed = allowsUri
    private var ownerCursor: Pair<ElementRef, () -> Unit>? = null

    private fun writeMessage(prompt: PasskeyPrompt) {
        val state = runner.state
        if (closed || state.mode != DriveMode.WAITING_FOR_YOU || state.passkeyApproval !== prompt ||
            payment?.prompt != null || !view.ownerWrites(prompt) || !prompt.canChoose(PasskeyChoice.YOUR_TURN)) return
        val target = state.passkeyTarget
        val ref = prompt.summary.element
        ownerCursor = if (target != null && target.ref == ref && !target.sensitive && target.frameOrigin == null &&
            target.frameReceiver == null && target.frameAncestors.isEmpty()) {
            browser.reserveMessageFocus(ref, prompt.summary.tabId)?.let { ref to it }
        } else null
        // Use the existing decline-and-handover transition. No focus operation runs until it has paused.
        if (!prompt.choose(PasskeyChoice.YOUR_TURN)) ownerCursor = null
    }

    private fun display(state: DriveState) {
        if (state.mode != DriveMode.YOUR_TURN) ownerCursor = null
        if (state.mode == DriveMode.STOPPED) observations?.close()
        else if (state.mode != DriveMode.DRIVING) observations?.invalidate(DriveInvalidation.UNAVAILABLE)
        if (state.mode in setOf(DriveMode.YOUR_TURN, DriveMode.YOU_ARE_DRIVING, DriveMode.STOPPED)) {
            running?.retireReferences()
        }
        if (state.mode == DriveMode.STOPPED) approvedFiles?.close()
        else if (state.pauseReason in setOf(PauseReason.LEFT, PauseReason.LOCKED, PauseReason.ACTIVITY_STOP))
            approvedFiles?.clear()
        else if (state.mode != DriveMode.DRIVING) approvedFiles?.interrupt()
        if (state.mode == DriveMode.STOPPED) {
            payment?.stop()
            updatePaymentWindow()
        } else payment?.updateMode()
        if (state.mode != DriveMode.DRIVING) reading?.let { completeRead(it, null) }
        val keepOn = state.mode == DriveMode.DRIVING || state.mode == DriveMode.WAITING_FOR_YOU
        if (keepOn) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else if (!hadKeepScreenOn) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderState(state)
        if (state.mode == DriveMode.STOPPED) {
            expiry?.close()
            expiry = null
            if (taskTabsEnabled) {
                payment?.close()
                browser.close()
            }
            onStop()
        }
    }

    private fun renderState(state: DriveState) {
        view.orderPage = if (state.mode == DriveMode.STOPPED) null else { offered ->
            browser.orderPage { site ->
                started && !closed && view.lineQuestions && activity.hasWindowFocus() && !offered.canRetry &&
                    scheduler.nowMillis() < endAt && payment?.prompt === offered &&
                    payment?.publishedStatus == PaymentStatus.YOUR_TURN && merchantAllowed(site) &&
                    site.host == offered.site
            }
        }
        view.writeMessage = if (state.mode == DriveMode.STOPPED) null else ::writeMessage
        val target = reading?.takeIf { it.state === state }?.target
        // B48 Part F: a point or key approval is presented with its crop and key, bound to this exact approval.
        state.approval?.let { approval ->
            val step = approval.step
            if (step != null && step.kind in b48Kinds) {
                val shot = when (step) {
                    is DriveStep.PointTap -> browser.screenshots.get(step.screenshot)
                    is DriveStep.PointDrag -> browser.screenshots.get(step.screenshot)
                    is DriveStep.PointScroll -> browser.screenshots.get(step.screenshot)
                    else -> null
                }
                view.bindB48Approval(approval, step, shot)
            }
        }
        // B48 Part F: a point step's passkey approval is presented with its crop, bound to this exact prompt.
        state.passkeyApproval?.let { prompt ->
            val step = state.passkeyStep
            if (step != null && step.kind in b48Kinds) {
                val shot = when (step) {
                    is DriveStep.PointTap -> browser.screenshots.get(step.screenshot)
                    is DriveStep.PointDrag -> browser.screenshots.get(step.screenshot)
                    is DriveStep.PointScroll -> browser.screenshots.get(step.screenshot)
                    else -> null
                }
                view.bindB48PasskeyApproval(prompt, step, shot, state.passkeyTarget)
            }
        }
        view.update(if (target == null) state else state.copy(activeTarget = target), client, task, endAt, payment?.prompt) {
            payment?.retryCheckout()
        }
        val cursor = ownerCursor
        ownerCursor = null
        if (cursor != null && !closed && view.lineQuestions && state.mode == DriveMode.YOUR_TURN &&
            cursor.first == state.handOff?.target?.ref && payment?.prompt == null)
            runCatching { cursor.second() }
    }

    private fun updatePaymentWindow() {
        val current = payment ?: return
        val protection = WindowProtection.of(activity.window)
        if (current.prompt != null) protection.hold(this) else protection.release(this)
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            runner.stop()
        } finally {
            try {
                lifecycle.close()
            } finally {
                try {
                    payment?.close()
                    updatePaymentWindow()
                    paymentWatch?.close()
                } finally {
                    browser.close()
                }
            }
        }
    }
}
