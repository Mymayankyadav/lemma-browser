// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import android.app.Activity
import android.view.View
import android.view.WindowManager
import org.json.JSONObject
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.collect.CollectionPage
import org.lemma.browser.agent.collect.captureCollectionPage
import org.lemma.browser.agent.deliverRead
import org.lemma.browser.agent.media.resolveMediaApp
import org.lemma.browser.agent.geckoObservations
import org.lemma.browser.agent.tabs.DriveInvalidation
import org.lemma.browser.agent.tabs.DriveObservationHost
import org.lemma.browser.agent.tabs.DriveObservations
import org.lemma.browser.agent.tabs.DriveReadGate
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.PersonalDriveNotice
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.approvals.DriveSetupSelection
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.approvals.completeMapRead
import org.lemma.browser.core.BrowserRuntime
import org.lemma.browser.guard.AuditChannel
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.DrivePolicy as NetworkDrivePolicy
import org.lemma.browser.guard.DriveScope
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.guard.configuration
import org.lemma.browser.guard.endpoint
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.net.URI
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture

/** Owns a B16 Drive seat. Mount [view] and present [showSetup] from the activity. UI thread only. */
class ClassifiedGeckoDriveSeat internal constructor(
    private val activity: Activity,
    runtime: GeckoRuntime,
    extension: WebExtension,
    initialPage: URI,
    theme: LemmaColors,
    policy: DrivePolicy,
    classifier: DriveClassifier,
    guard: DriveGuard,
    private val audit: DriveAudit,
    allowsUri: (URI) -> Boolean,
    receiveDownload: (WebResponse) -> Boolean,
    onTabSession: (String, GeckoSession) -> Unit,
    private val network: GuardedNetwork? = null,
    approvalAuthority: ApprovalAuthority? = null,
    private val taskTabsEnabled: Boolean = false,
    private val personalHandoff: ((String, GeckoSession, URI?) -> Unit)? = null,
    verifyPersonalScreenLock: ((String, () -> Unit) -> Unit)? = null,
    private val onStop: () -> Unit,
) : AutoCloseable {
    constructor(
        activity: Activity,
        runtime: GeckoRuntime,
        extension: WebExtension,
        initialPage: URI,
        theme: LemmaColors,
        policy: ClassifiedDrivePolicy,
        guard: DriveGuard,
        audit: DriveAudit,
        allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean,
        onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
        onStop: () -> Unit,
    ) : this(activity, runtime, extension, initialPage, theme, policy, policy.classifier, guard, audit, allowsUri,
        receiveDownload, onTabSession, onStop = onStop)

    constructor(
        activity: Activity,
        runtime: GeckoRuntime,
        extension: WebExtension,
        initialPage: URI,
        theme: LemmaColors,
        policy: ClassifiedDrivePolicy,
        guard: DriveGuard,
        audit: DriveAudit,
        allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean,
        onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
        approvalAuthority: ApprovalAuthority?,
        onStop: () -> Unit,
    ) : this(activity, runtime, extension, initialPage, theme, policy, policy.classifier, guard, audit, allowsUri,
        receiveDownload, onTabSession, approvalAuthority = approvalAuthority, onStop = onStop)

    internal class GuardedNetwork(val owner: NetworkGuard, val scope: DriveScope, val watchSession: Boolean = true)

    private class MapRead(
        val binding: GeckoDriveBrowser.ReadBinding, val state: DriveState, val mediaInfo: Boolean,
        val reply: CompletableFuture<MappedPage>,
    ) {
        var pending: CompletableFuture<GuardedPage>? = null
        var deadline: AutoCloseable? = null
        var target: StepTarget? = null
    }

    private data class Session(val client: String, val task: String, val expiresAt: Long)

    private val b48Kinds = setOf(org.lemma.browser.agent.StepKind.POINT_TAP, org.lemma.browser.agent.StepKind.POINT_DRAG,
        org.lemma.browser.agent.StepKind.POINT_SCROLL, org.lemma.browser.agent.StepKind.KEY, org.lemma.browser.agent.StepKind.TYPE_FOCUSED)

    private val scheduler = AndroidDriveScheduler()
    private val gecko = DriveGeckoView(activity)
    private lateinit var runner: ClassifiedStepRunner
    private val lifecycle = DriveLifecycle(activity, gecko,
        passkeyApproval = { if (::runner.isInitialized) runner.state.passkeyApproval else null },
        onBrowserAvailable = { if (::runner.isInitialized) runner.stepRunner.onBrowserAvailable() },
        pause = { if (::runner.isInitialized) runner.pause(it) },
    )
    private val browser = GeckoDriveBrowser(gecko, runtime, extension, lifecycle::isAvailable, allowsUri,
        receiveDownload, allowOwnedPopups = true, onTabSession = onTabSession, handoffPersonal = personalHandoff)
    private val reader = GuardedPageReader(browser, guard, scheduler)
    private val keepScreenOn = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    private val keptScreenOn = activity.window.attributes.flags and keepScreenOn != 0
    private var session: Session? = null
    private var expiry: AutoCloseable? = null
    private var reading: MapRead? = null
    private val reads = DriveReadGate(scheduler) { reading != null }
    private val collectionSelections = linkedMapOf<String, CollectionPage>()
    private var paymentObservation: AutoCloseable? = null
    private var restoringGuard = false
    private var closed = false

    val view = DriveChrome(activity, theme, scheduler,
        { runner.pause(PauseReason.TAKE_OVER) }, ::giveBack, { runner.stop() },
        { id, choice -> runner.decide(id, choice) }, browser::crop, browser::locate, { runner.pause(it) },
        browser::locateForDisplay, { browser.refreshApproval(runner.stepRunner, it) })

    init {
        if (taskTabsEnabled) browser.enableTaskTabs()
        val taskPolicy = if (taskTabsEnabled) browser.protectTaskPolicy(policy) { binding, site ->
            PersonalDriveNotice.requestRead(view, browser, scheduler, binding, site, verifyPersonalScreenLock,
                active = { !closed && runner.state.mode != DriveMode.STOPPED },
                takeOver = { runner.pause(PauseReason.TAKE_OVER) })
        } else policy
        runner = classifiedRunner(browser, taskPolicy, classifier, guard, audit, scheduler, ::display, { view.showBlocked() },
            approvalAuthority)
        if (taskTabsEnabled) configureTaskGroup({ emptyList() }, {})
        // B48 Part F: the ripple and the key label appear only after the browser has delivered the input.
        browser.onTrustedDispatch = { step, screenshot -> view.showDispatchedB48Step(step, gecko, screenshot) }
        try {
            if (network != null) {
                if (network.watchSession) network.owner.watchSession(::close)
                paymentObservation = network.owner.observePayments({ _, _, _ -> gatewayDenied(network.owner) },
                    { _, _, _ -> null }, ::close)
            }
            view.setBrowserView(gecko)
            browser.openOwnerPage(initialPage)
        } catch (failure: RuntimeException) {
            runCatching { stopObservingPayments() }
            runCatching { lifecycle.close() }
            runCatching { browser.close() }
            throw failure
        }
    }

    private var observations: DriveObservations? = null

    /** Install once from the native task host. With no host, workflow waits are disabled. */
    fun bindWorkflowObservations(host: DriveObservationHost): DriveObservations {
        org.lemma.browser.core.BrowserRuntime.requireUiThread()
        check(taskTabsEnabled && !closed && runner.state.mode != DriveMode.STOPPED && observations == null)
        return geckoObservations(scheduler, host, browser, runner,
            { session?.expiresAt?.takeUnless { closed } }, ::read,
            { step, renew -> reads.command { runner.runBoundCommand(listOf(step), renew) } }
        ).also { observations = it }
    }

    fun showSetup(request: DriveSetupRequest, configure: (DriveSetupSelection) -> Boolean) {
        if (closed || session != null || runner.state.mode == DriveMode.STOPPED) return
        view.showSetup(request) start@{ selection ->
            if (!lifecycle.isAvailable() || !configure(selection) || closed || session != null) return@start false
            val duration = selection.minutes * 60_000L
            session = Session(request.client, selection.task, scheduler.nowMillis() + duration)
            if (!runner.giveBack()) {
                session = null
                return@start false
            }
            expiry = scheduler.after(duration, runner::stop)
            true
        }
    }

    fun run(steps: List<DriveStep>): CompletableFuture<List<StepResult>> = when {
        session == null || runner.state.mode == DriveMode.STOPPED -> failed("Drive is not active")
        else -> reads.command { runner.run(steps) }
    }

    fun runBound(steps: List<org.lemma.browser.agent.BoundDriveStep>): CompletableFuture<List<StepResult>> = when {
        session == null || runner.state.mode == DriveMode.STOPPED -> failed("Drive is not active")
        else -> reads.command { runner.runBound(steps) }
    }

    fun read(request: PageRead = PageRead()): CompletableFuture<MappedPage> {
        val binding = browser.readBinding()
        if (binding == null || reads.busy || !runner.canRead(binding.context)) return failed("Drive cannot read this page")
        val state = runner.state
        val job = MapRead(binding, state, request.mediaInfo, browser.readReply(binding, request) {
            state === runner.state && runner.canRead(binding.context)
        })
        reading = job
        job.deadline = scheduler.after(15_000) { finishRead(job, null) }
        val beforeRead: (() -> CompletableFuture<Boolean>)? = if (request.scope == PageScope.ELEMENT) {
            { outline(job, request) }
        } else null
        val pending = reader.read(binding, request, { reading === job && authorized(job) }, beforeRead)
        job.pending = pending
        if (reading !== job) pending.cancel(false)
        pending.whenComplete { result, _ -> scheduler.dispatch { finishRead(job, result) } }
        job.reply.whenComplete { _, _ ->
            if (job.reply.isCancelled) scheduler.dispatch { finishRead(job, null) }
        }
        return job.reply
    }

    /** Returns the OS-L46 shape after the existing guarded and audited page read. */
    fun readMediaInfo(): CompletableFuture<JSONObject> {
        val binding = browser.readBinding() ?: return failed("Drive cannot read media")
        return read(PageRead.mediaInfo()).thenApply { page ->
            val media = page.data.getJSONArray("media")
            val appLink = resolveMediaApp(activity, binding.context.page.toASCIIString()) != null
            for (index in 0 until media.length()) media.getJSONObject(index).put("app_link", appLink)
            JSONObject().put("media", media)
        }
    }

    private fun outline(job: MapRead, request: PageRead): CompletableFuture<Boolean> =
        browser.readTarget(job.binding, request).thenCompose { target ->
            if (target == null || reading !== job || !authorized(job)) CompletableFuture.completedFuture(false)
            else CompletableFuture<Boolean>().also { ready ->
                job.target = target
                renderState(runner.state)
                view.afterReadOutline(target) { ready.complete(reading === job && authorized(job)) }
            }
        }

    private fun authorized(job: MapRead): Boolean = !job.reply.isCancelled && job.state === runner.state &&
        job.binding == browser.readBinding() && runner.canRead(job.binding.context)

    private fun finishRead(job: MapRead, result: GuardedPage?) {
        if (reading !== job) {
            result?.page?.screenshot?.recycle()
            return
        }
        reading = null
        reads.publishing(job.reply)
        job.deadline?.close()
        job.pending?.cancel(false)
        if (job.target != null) runCatching { renderState(runner.state) }
        val publication = result?.publication?.takeIf { authorized(job) }
        browser.watchPublication(job.reply, result?.page)
        val audited = CompletableFuture<MappedPage>()
        audited.whenComplete { page, failure ->
            if (failure != null) {
                browser.discardUnpublishedScreenshot()
                job.reply.completeExceptionally(failure)
            } else if (!authorized(job)) {
                page.screenshot?.recycle()
                browser.discardUnpublishedScreenshot()
                job.reply.completeExceptionally(IllegalStateException("The collection page or session changed"))
            } else {
                if (!job.mediaInfo) {
                    runCatching { captureCollectionPage(job.binding, page.data) }.getOrNull()?.let { selected ->
                        collectionSelections[page.data.getString("id")] = selected
                        while (collectionSelections.size > 64) collectionSelections.remove(collectionSelections.keys.first())
                    }
                }
                // B48 Part A: the point-addressable store receives the screenshot only here, after the
                // guard check and the audit record of this read. A screenshot that cannot be retained
                // is not delivered at all.
                if (!job.reply.deliverRead(page, browser::publishedPage)) {
                    page.screenshot?.recycle()
                    browser.discardUnpublishedScreenshot()
                }
            }
        }
        try {
            val context = job.binding.context
            if (job.mediaInfo) {
                val page = result?.page?.takeIf { publication != null && it.snapshotProof === publication.snapshot }
                page?.sourceProof = publication?.sourceProof
                audit.record(DriveAuditEvent(context.step.kind, context.tabId, page?.displayOrigin(context.page),
                    if (page == null) StepOutcome.BLOCKED else StepOutcome.APPLIED, DriveStep.MediaInfo.action))
                if (page == null) audited.completeExceptionally(IllegalStateException("Media read was blocked"))
                else audited.complete(page)
            } else audit.completeMapRead(context, result?.page, publication, audited)
        } catch (failure: RuntimeException) {
            audited.completeExceptionally(failure)
            runner.stop()
        }
    }

    fun listTabs(): CompletableFuture<List<DriveTab>> {
        val binding = browser.readBinding() ?: return failed("Drive cannot read the tab list")
        if (!runner.canRead(binding.context)) return failed("Drive cannot read the tab list")
        return runner.stepRunner.readTabs(binding.context, { browser.readBinding() == binding }) {
            read().thenApply { it.tabLabel(binding.context.page) }
        }
    }

    fun tabBadges(): List<Pair<String, View>> = runner.tabs().map { it.id to view.tabBadge(it) }
    /** A snapshot lookup binds selection to its original read; null asks for the current native identity. */
    fun collectionPage(snapshotId: String? = null): CollectionPage? {
        val current = browser.readBinding()?.takeIf { runner.canRead(it.context) }?.let(::CollectionPage) ?: return null
        return if (snapshotId == null) current else collectionSelections[snapshotId]?.takeIf { it == current }
    }
    fun configureTaskGroup(files: () -> List<org.lemma.browser.approvals.DriveEndFile>, openTaskChat: () -> Unit) {
        check(taskTabsEnabled)
        view.setTaskTabTitles(browser.ownerTitles)
        view.setTaskGroup(browser::tabs, browser::selectOwnerTab, browser::openOwnerPrivateTab,
            browser::closeOwnerTab, files, openTaskChat,
            switchMode = browser::switchOwnerProfile, canSwitch = { personalHandoff != null },
            openPersonal = browser::openOwnerPersonalTab,
            pendingRequest = { runner.stepRunner.hasPendingWork() || browser.hasPendingRequests() })
    }

    fun showModeSwitch() {
        if (!taskTabsEnabled) return
        browser.currentTabBinding()?.tabRef?.let(view::showTaskProfileSwitch)
    }

    fun setTaskTabActivity(activity: Map<String, String>) = view.setTaskTabActivity(activity)
    fun showTaskGroup() = view.showTaskGroup()
    fun setTabTray(tray: View?) = view.setTabTray(tray)
    fun onPictureInPictureModeChanged(active: Boolean) = lifecycle.onPictureInPictureModeChanged(active)

    private fun gatewayDenied(owner: NetworkGuard) {
        if (closed || runner.state.mode == DriveMode.STOPPED) return
        if (session == null || restoringGuard) {
            close()
            return
        }
        try {
            runner.pauseForNetworkPayment {
                CompletableFuture<Unit>().also { revoked ->
                    owner.pauseDrive().accept({ revoked.complete(Unit) }, { error ->
                        revoked.completeExceptionally(error ?: IllegalStateException("The guard did not stop"))
                    })
                }
            }
        } catch (_: RuntimeException) {
            close()
        }
    }

    private fun giveBack() {
        if (runner.giveBack() || restoringGuard || !runner.canResumeNetworkPayment()) return
        val scope = network ?: return
        restoringGuard = true
        try {
            scope.owner.drive(scope.scope).accept({
                restoringGuard = false
                if (!closed && runner.state.mode != DriveMode.STOPPED && !runner.resumeNetworkPayment()) close()
            }, { close() })
        } catch (_: RuntimeException) {
            close()
        }
    }

    private fun stopObservingPayments() {
        val observation = paymentObservation
        paymentObservation = null
        observation?.close()
    }

    private fun display(state: DriveState) {
        if (state.mode == DriveMode.STOPPED) observations?.close()
        else if (state.mode != DriveMode.DRIVING) observations?.invalidate(DriveInvalidation.UNAVAILABLE)
        if (state.mode != DriveMode.DRIVING) reading?.let { finishRead(it, null) }
        if (state.mode == DriveMode.DRIVING || state.mode == DriveMode.WAITING_FOR_YOU) activity.window.addFlags(keepScreenOn)
        else if (!keptScreenOn) activity.window.clearFlags(keepScreenOn)
        renderState(state)
        if (state.mode == DriveMode.STOPPED) {
            collectionSelections.clear()
            view.dismissSheet()
            expiry?.close()
            expiry = null
            try {
                stopObservingPayments()
                if (taskTabsEnabled) browser.close()
            } finally {
                onStop()
            }
        }
    }

    private fun renderState(state: DriveState) {
        val current = session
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
        view.update(if (target == null) state else state.copy(activeTarget = target),
            current?.client.orEmpty(), current?.task.orEmpty(), current?.expiresAt ?: 0)
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            runner.stop()
        } finally {
            try {
                stopObservingPayments()
            } finally {
                try {
                    lifecycle.close()
                } finally {
                    browser.close()
                }
            }
        }
    }

    private fun <T> failed(message: String): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(IllegalStateException(message)) }

    companion object {
        private val guardedRuntimes = WeakHashMap<GeckoRuntime, Any>()

        /** Install and acknowledge full B13 on a dedicated Drive runtime before opening its first tab. */
        fun openGuarded(
            activity: Activity,
            runtime: GeckoRuntime,
            extension: WebExtension,
            initialPage: URI,
            theme: LemmaColors,
            policy: ClassifiedDrivePolicy,
            networkPolicy: NetworkDrivePolicy,
            networkAudit: AuditDestination,
            guard: DriveGuard,
            audit: DriveAudit,
            allowsUri: (URI) -> Boolean,
            receiveDownload: (WebResponse) -> Boolean,
            onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
            approvalAuthority: ApprovalAuthority? = null,
            taskTabsEnabled: Boolean = false,
            personalHandoff: ((String, GeckoSession, URI?) -> Unit)? = null,
            verifyPersonalScreenLock: ((String, () -> Unit) -> Unit)? = null,
            onStop: () -> Unit,
        ): GeckoResult<ClassifiedGeckoDriveSeat> {
            BrowserRuntime.requireUiThread()
            require(initialPage.ruleOrigin()?.value == networkPolicy.site) { "The first page must belong to the guarded site" }
            check(runtime !in guardedRuntimes) { "The Drive runtime already has a seat" }
            val claim = Any()
            guardedRuntimes[runtime] = claim
            val opened = GeckoResult<ClassifiedGeckoDriveSeat>()
            var network: NetworkGuard? = null
            var opening: ClassifiedGeckoDriveSeat? = null
            var published = false

            fun park(settled: (Throwable?) -> Unit = {}) {
                val owner = network
                network = null
                fun complete(error: Throwable?) {
                    if (guardedRuntimes[runtime] === claim) guardedRuntimes.remove(runtime)
                    settled(error)
                }
                try {
                    if (owner == null) complete(null)
                    else owner.stop().accept({ complete(null) }, ::complete)
                } catch (failure: RuntimeException) {
                    complete(failure)
                }
            }

            fun fail(error: Throwable?) {
                val failure = error ?: IllegalStateException("The guarded seat could not open")
                runCatching { opening?.close() }.exceptionOrNull()?.takeUnless { it === failure }?.let(failure::addSuppressed)
                opening = null
                park { cleanup ->
                    cleanup?.takeUnless { it === failure }?.let(failure::addSuppressed)
                    opened.completeExceptionally(failure)
                }
            }

            try {
                val channel = AuditChannel(networkAudit.endpoint(activity))
                val scope = DriveScope(networkPolicy.configuration().put("ownedWrites", true), channel) { source, destination, action ->
                    GeckoResult.fromValue(networkPolicy.evaluate(source, destination, action))
                }
                NetworkGuard.fullOwner(activity, runtime, channel).then { installed ->
                    val owner = checkNotNull(installed)
                    network = owner
                    owner.drive(scope).map {
                        check(!activity.isFinishing && !activity.isDestroyed) { "The Drive activity has ended" }
                        val seat = ClassifiedGeckoDriveSeat(activity, runtime, extension, initialPage, theme, policy,
                            policy.classifier, guard, audit, allowsUri, receiveDownload, onTabSession,
                            GuardedNetwork(owner, scope), approvalAuthority, taskTabsEnabled,
                            personalHandoff, verifyPersonalScreenLock) {
                            if (published) {
                                park()
                                onStop()
                            }
                        }
                        opening = seat
                        seat
                    }
                }.accept({ seat ->
                    if (seat == null || seat.closed) fail(null)
                    else {
                        opening = null
                        published = true
                        opened.complete(seat)
                    }
                }, ::fail)
            } catch (failure: RuntimeException) {
                fail(failure)
            }
            return opened
        }
    }
}
