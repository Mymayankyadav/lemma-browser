// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.app.Activity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveBrowser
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
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.payment.DrivePaymentBoundary
import org.lemma.browser.agent.payment.PaymentHandover
import org.lemma.browser.agent.payment.PaymentLink
import org.lemma.browser.agent.payment.PaymentReadProof
import org.lemma.browser.agent.payment.PaymentStatus
import org.lemma.browser.guard.NetworkGuard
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
        if (!reply.complete(accepted)) accepted.screenshot?.recycle()
    } else {
        page?.screenshot?.recycle()
        reply.completeExceptionally(IllegalStateException(paymentStatus?.wireValue ?: "Page map was blocked"))
    }
}

/** Owns the native browser plane. Pass a payment handover callback to enable it on a Drive-owned runtime. */
class GeckoDriveSeat(
    private val activity: Activity,
    runtime: GeckoRuntime,
    extension: WebExtension,
    initialPage: URI,
    theme: LemmaColors,
    policy: DriveRulePolicy,
    private val guard: DriveGuard,
    private val audit: DriveAudit,
    allowsUri: (URI) -> Boolean,
    receiveDownload: (WebResponse) -> Boolean,
    onTabSession: (String, GeckoSession) -> Unit,
    private val onStop: () -> Unit,
    paymentHandover: PaymentHandover?,
) : AutoCloseable {
    constructor(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, initialPage: URI, theme: LemmaColors,
        policy: DriveRulePolicy, guard: DriveGuard, audit: DriveAudit, allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean, onTabSession: (String, GeckoSession) -> Unit, onStop: () -> Unit,
    ) : this(activity, runtime, extension, initialPage, theme, policy, guard, audit, allowsUri, receiveDownload,
        onTabSession, onStop, null)

    private val scheduler = AndroidDriveScheduler()
    private val gecko = DriveGeckoView(activity)
    private lateinit var runner: StepRunner
    private val lifecycle = DriveLifecycle(activity, gecko) { reason ->
        if (reason in setOf(PauseReason.LEFT, PauseReason.LOCKED, PauseReason.PICTURE_IN_PICTURE)) payment?.revokeTouch()
        if (::runner.isInitialized) runner.pause(reason)
    }
    private var payment: DrivePaymentBoundary? = null
    private var paymentWatch: AutoCloseable? = null
    private var ready = false
    private val browser = GeckoDriveBrowser(gecko, runtime, extension, lifecycle::isAvailable, allowsUri, receiveDownload) { id, session ->
        onTabSession(id, session)
        payment?.bind(session)
    }
    private var endAt = 0L
    private var started = false
    private var expiry: AutoCloseable? = null
    private var client = ""
    private var task = ""
    private class Read(val binding: GeckoDriveBrowser.ReadBinding, val state: DriveState) {
        val reply = CompletableFuture<MappedPage>()
        var lease: GuardLease? = null
        var deadline: AutoCloseable? = null
        var target: StepTarget? = null
        var page: MappedPage? = null
        var paymentProof: PaymentReadProof? = null
    }

    private var reading: Read? = null
    private var closed = false
    private val hadKeepScreenOn = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    private val hadSecureWindow = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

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
        browser::locateForDisplay, { browser.refreshApproval(runner, it) })

    init {
        val checked = if (paymentHandover == null) browser else object : DriveBrowser by browser {
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
                payment?.allowStep(step)?.thenCompose { allowed ->
                    if (allowed) browser.prepare(step) else CompletableFuture.completedFuture(null)
                } ?: CompletableFuture.completedFuture(null)

            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                val boundary = payment ?: return CompletableFuture.completedFuture(false)
                val action = step.context.step
                val finishPayment = boundary.beginStep(action)
                val performed = try {
                    browser.perform(step, stillAuthorized)
                } catch (failure: RuntimeException) {
                    finishPayment(false)
                    throw failure
                }
                return performed.thenCompose { applied ->
                    finishPayment(applied)
                    if (applied && stillAuthorized()) boundary.confirmStep(action)
                    else CompletableFuture.completedFuture(false)
                }.whenComplete { _, failure -> if (failure != null) finishPayment(false) }
            }
        }
        val stepPolicy = if (paymentHandover == null) policy else DrivePolicy { context ->
            val decision = policy.evaluate(context)
            // The host's existing DriveRulePolicy may have a merchant-specific payment classifier.
            if (decision is StepPermission.YourTurn && decision.prompt == "Complete the payment yourself") {
                payment?.refusePaymentRequest()
                StepPermission.Block
            } else decision
        }
        val stepAudit = DriveAudit { event ->
            audit.record(if (payment?.prompt != null && event.outcome != StepOutcome.APPLIED) {
                event.copy(outcome = StepOutcome.YOUR_TURN)
            } else event)
        }
        runner = StepRunner(checked, stepPolicy, guard, stepAudit, scheduler, ::display, { view.showBlocked() })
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
            }, runner::stop, PaymentHandover { status ->
                try {
                    handover.onStatus(status)
                } catch (_: RuntimeException) {
                    runner.stop()
                }
            })
            val watch = network.observePayments(boundary::gatewayRequest, runner::stop)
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

    fun run(steps: List<DriveStep>): CompletableFuture<List<StepResult>> =
        if (reading != null) failed("A page map is in progress") else {
            val boundary = payment
            if (boundary == null) runner.run(steps)
            else runner.run(steps.map(PaymentLink::forRunner)).thenApply { outcomes ->
                val last = outcomes.last()
                if (boundary.prompt != null && last.outcome != StepOutcome.APPLIED) {
                    outcomes.dropLast(1) + last.copy(outcome = StepOutcome.YOUR_TURN)
                } else outcomes
            }
        }

    fun read(request: PageRead = PageRead()): CompletableFuture<MappedPage> {
        val binding = browser.readBinding()
        if (payment?.prompt != null) return failed(PaymentStatus.YOUR_TURN.wireValue)
        if (binding == null || reading != null || !runner.canRead(binding.context)) return failed("Drive cannot read this page")
        val job = Read(binding, runner.state)
        reading = job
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

    private fun authorizedRead(job: Read): Boolean = job.state === runner.state && payment?.canRead() != false &&
        browser.readBinding() == job.binding && runner.canRead(job.binding.context)

    private fun completeRead(job: Read, publication: PageMapper.ReadPublication?) {
        if (reading !== job) return
        reading = null
        val page = job.page
        job.page = null
        runCatching { job.deadline?.close() }
        if (job.target != null) runCatching { renderState(runner.state) }
        val current = publication?.takeIf { it.snapshot === page?.snapshotProof && authorizedRead(job) }
        if (current == null) runCatching { job.lease?.cancel() }
        try {
            val paymentStatus = PaymentStatus.YOUR_TURN.takeIf { payment?.prompt != null }
            audit.completeMapRead(job.binding.context, page, current, job.reply, paymentStatus)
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
    fun listTabs(): CompletableFuture<List<DriveTab>> {
        if (payment?.prompt != null) return failed(PaymentStatus.YOUR_TURN.wireValue)
        val binding = browser.readBinding() ?: return failed("Drive cannot read the tab list")
        return runner.readTabs(binding.context, { browser.readBinding() == binding }) {
            read().thenApply { page -> page.tabLabel(binding.context.page) }
        }
    }

    fun setTabTray(tray: View?) = view.setTabTray(tray)

    fun onPictureInPictureModeChanged(active: Boolean) = lifecycle.onPictureInPictureModeChanged(active)

    private fun display(state: DriveState) {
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
            onStop()
        }
    }

    private fun renderState(state: DriveState) {
        val target = reading?.takeIf { it.state === state }?.target
        view.update(if (target == null) state else state.copy(activeTarget = target), client, task, endAt, payment?.prompt)
    }

    private fun updatePaymentWindow() {
        if (payment?.prompt != null) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else if (payment != null && !hadSecureWindow) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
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
