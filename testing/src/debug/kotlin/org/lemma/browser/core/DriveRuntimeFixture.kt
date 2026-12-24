// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveMode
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
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.payment.DrivePaymentBoundary
import org.lemma.browser.agent.payment.PaymentHandover
import org.lemma.browser.agent.payment.PaymentStatus
import org.lemma.browser.agent.payment.PaymentStepAudit
import org.lemma.browser.agent.payment.paymentBrowser
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.approvals.completeMapRead
import org.lemma.browser.guard.AuditChannel
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.guard.endpoint
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Gives Drive instrumentation the runtime already owned by the debug browser activity. */
object DriveRuntimeFixture {
    fun runtime(context: Context): GeckoRuntime = BrowserRuntime.personalFixtureRuntime(context)

    fun hasScreenshot(browser: GeckoDriveBrowser, ref: org.lemma.browser.agent.ScreenshotRef): Boolean =
        browser.screenshots.get(ref) != null

    /** Use the real payment and network boundaries with a policy limited to the loopback fixture. */
    fun gatewayCheckout(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, merchant: URI, allowHosted: Boolean,
        audit: DriveAudit, networkAudit: NetworkAudit, handover: PaymentHandover,
    ): GeckoResult<GatewayCheckout> = NetworkGuard.paymentMonitor(activity, runtime).then { installed ->
        val network = checkNotNull(installed)
        val sink = AuditDestination("b24-gateway-${UUID.randomUUID()}", networkAudit)
        network.watchPaymentGateways(network.gatewayHosts() + "localhost", AuditChannel(sink.endpoint(activity)))
            .map { GatewayCheckout(activity, runtime, extension, merchant, allowHosted, network, audit, handover) }
    }

    class GatewayCheckout internal constructor(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, private val merchant: URI, allowHosted: Boolean,
        network: NetworkGuard, audit: DriveAudit, handover: PaymentHandover,
    ) : AutoCloseable {
        private val scheduler = AndroidDriveScheduler()
        private val gecko = DriveGeckoView(activity)
        private lateinit var boundary: DrivePaymentBoundary
        private val stepAudit = PaymentStepAudit()
        private val navigationStages = ArrayDeque<String>()
        private val usesOwnerTap = merchant.rawQuery == "owner"
        private var startupInspection: Pair<GeckoDriveBrowser.ReadBinding, CompletableFuture<Boolean>>? = null
        private val hosted = URI("http://localhost:${merchant.port}/b24-hosted.html")
        var gatewayRefusedByHost = false
            private set
        private val browser = GeckoDriveBrowser(gecko, runtime, extension, { true }, {
            it.scheme == "http" && it.port == merchant.port &&
                (it.host == merchant.host || allowHosted && it.host == hosted.host)
        }, { false }) { id, session ->
            val progress = checkNotNull(session.progressDelegate)
            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    stage("$id start ${url.substringBefore('?')}")
                    progress.onPageStart(session, url)
                }
                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    stage("$id stop $success")
                    progress.onPageStop(session, success)
                }
            }
            val navigation = checkNotNull(session.navigationDelegate)
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest) =
                    navigation.onLoadRequest(session, request)?.map { decision ->
                        if (request.uri == hosted.toString() && decision == AllowOrDeny.DENY) gatewayRefusedByHost = true
                        decision
                    }

                override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest) =
                    navigation.onSubframeLoadRequest(session, request)

                override fun onLocationChange(
                    session: GeckoSession, url: String?, perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                    hasUserGesture: Boolean,
                ) {
                    stage("$id location ${url?.substringBefore('?')}")
                    navigation.onLocationChange(session, url, perms, hasUserGesture)
                }
                override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                    stage("$id error ${error.code} ${uri?.substringBefore('?')}")
                    return navigation.onLoadError(session, uri, error)
                }
            }
            boundary.bind(session)
        }
        private val runner = StepRunner(paymentBrowser(browser) { boundary }, { context ->
            if (context.destination?.let { it.scheme == "http" && it.host == merchant.host && it.port == merchant.port } == true) {
                StepPermission.Allow
            } else StepPermission.Block
        }, allowRead, audit, scheduler, { display() })
        val view = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, { runner.pause(PauseReason.TAKE_OVER) }, {
            if (runner.giveBack()) boundary.resolve(PaymentStatus.FINISHED)
            display()
        }, runner::stop, runner::decide, browser::crop, browser::locate)
        private val watch: AutoCloseable

        init {
            boundary = DrivePaymentBoundary(activity, gecko, scheduler, network,
                { runner.state.mode in setOf(DriveMode.DRIVING, DriveMode.WAITING_FOR_YOU) }, {
                    if (runner.state.mode == DriveMode.DRIVING) runner.pause(PauseReason.TAKE_OVER) else display()
                }, runner::stop, stepAudit, handover)
            watch = network.observePayments(boundary::gatewayRequest, boundary::ownerGateway, runner::stop)
            view.setBrowserView(boundary.touchSurface().apply { addView(gecko) })
            activity.setContentView(view)
            browser.openOwnerPage(merchant)
        }

        fun start(): Boolean {
            val binding = browser.readBinding() ?: return false
            if (usesOwnerTap) {
                if (binding.context.page != merchant) return false
                // The direct gateway denial can settle before the payment probe identifies its tab.
                val inspection = startupInspection?.takeIf { it.first == binding }?.second
                    ?: boundary.inspect().also { startupInspection = binding to it }
                if (!inspection.isDone) return false
                if (!inspection.getNow(false)) {
                    startupInspection = null
                    return false
                }
            }
            return runner.giveBack()
        }

        fun run(step: DriveStep): CompletableFuture<List<StepResult>> {
            val batch = stepAudit.track { runner.run(listOf(step)) }
            if (!usesOwnerTap) return batch
            return batch.thenCompose { result ->
                if (boundary.publishedStatus == PaymentStatus.YOUR_TURN) {
                    awaitCheckoutFrame().thenApply { result }
                } else CompletableFuture.completedFuture(result)
            }
        }

        private fun awaitCheckoutFrame(): CompletableFuture<Unit> {
            val ready = CompletableFuture<Unit>()
            val session = gecko.session
            val deadline = scheduler.after(5_000) {
                ready.completeExceptionally(
                    IllegalStateException("The merchant checkout did not draw at its handoff size. ${trace()}")
                )
            }
            ready.whenComplete { _, _ -> deadline.close() }

            fun capture() {
                if (ready.isDone) return
                if (gecko.session !== session || boundary.publishedStatus != PaymentStatus.YOUR_TURN) {
                    ready.completeExceptionally(
                        IllegalStateException("The merchant checkout changed before the owner tap. ${trace()}")
                    )
                    return
                }
                if (!browser.isAvailable() || view.isLayoutRequested || gecko.isLayoutRequested ||
                    gecko.width == 0 || gecko.height == 0
                ) {
                    gecko.postOnAnimation(::capture)
                    return
                }
                val width = gecko.width
                val height = gecko.height
                val pixels = try {
                    gecko.capturePixels()
                } catch (_: IllegalStateException) {
                    gecko.postOnAnimation(::capture)
                    return
                }
                pixels.accept({ frame ->
                    val matchesSize = frame != null && frame.width == width && frame.height == height
                    frame?.recycle()
                    gecko.post {
                        if (ready.isDone) return@post
                        val current = matchesSize && gecko.session === session && browser.isAvailable() &&
                            boundary.publishedStatus == PaymentStatus.YOUR_TURN &&
                            gecko.width == width && gecko.height == height &&
                            !view.isLayoutRequested && !gecko.isLayoutRequested
                        if (current) ready.complete(Unit) else gecko.postOnAnimation(::capture)
                    }
                }, { gecko.postOnAnimation(::capture) })
            }

            // The payment band resizes the Gecko view. Use a compositor frame at the new
            // size before the test calculates the coordinates for its single physical tap.
            gecko.postOnAnimation(::capture)
            return ready
        }

        fun selectedTab() = runner.tabs().singleOrNull()?.takeIf(DriveTab::selected)?.id
        fun trace() = "available=${browser.isAvailable()} attached=${gecko.isAttachedToWindow} shown=${gecko.isShown} " +
            "focus=${gecko.hasWindowFocus()} size=${gecko.width}x${gecko.height} ime=${gecko.keyboardVisible()} " +
            "read=${browser.readBinding() != null} " +
            "mode=${runner.state.mode} tabs=${runner.tabs().map { it.id to it.selected }} " + navigationStages.joinToString(" | ")

        private fun stage(value: String) {
            if (navigationStages.size == 12) navigationStages.removeFirst()
            navigationStages.addLast(value)
        }

        private fun display() {
            if (runner.state.mode == DriveMode.STOPPED) boundary.stop() else boundary.updateMode()
            view.update(runner.state, "Claude", "Checkout fixture", scheduler.nowMillis() + 60_000, boundary.prompt,
                boundary::retryCheckout)
        }

        override fun close() {
            try {
                runner.stop()
                boundary.close()
            } finally {
                watch.close()
                browser.close()
            }
        }
    }

    class ProofTrace {
        private val stages = ArrayDeque<String>()
        private var delayedValidationPostedAt: Long? = null
        private var hitDelayMillis = 0L
        private var pressedDelayMillis = 0L
        var validations = 0
            private set
        var hitRequests = 0
            private set
        var delayedHits = 0
            private set
        var delayedPresses = 0
            private set

        /** Delay the validated hit proof before the production gesture is pressed. */
        fun delayNextHit(milliseconds: Long) {
            require(milliseconds in 1L..1_500L)
            hitDelayMillis = milliseconds
        }

        /** Trap any regression that waits for a WebExtension reply while pressed. */
        fun delayNextPressed(milliseconds: Long) {
            require(milliseconds in 1L..1_500L)
            pressedDelayMillis = milliseconds
        }

        fun attach(session: GeckoSession, extension: WebExtension) {
            val mapper = session.webExtensionController.getMessageDelegate(extension, "lemma.page_map") as PageMapper
            mapper.proofReplyDelayMillis = { operation ->
                if (operation == "input-validate") {
                    validations++
                    // The mapper invokes this hook after posting and before delaying the reply.
                    delayedValidationPostedAt = if (hitDelayMillis > 0) SystemClock.uptimeMillis() else null
                }
                if (operation == "input-hit") hitRequests++
                if (operation == "input-validate" && hitDelayMillis > 0) {
                    val delay = hitDelayMillis
                    hitDelayMillis = 0
                    delayedHits++
                    delay
                } else if (operation == "input-pressed" && pressedDelayMillis > 0) {
                    val delay = pressedDelayMillis
                    pressedDelayMillis = 0
                    delayedPresses++
                    delay
                } else 0L
            }
            mapper.onProofResult = { operation, status ->
                if (operation != "input-locate" && operation != "read") {
                    // Observe the raw reply separately from the eventual refusal or tap report.
                    val posted = delayedValidationPostedAt
                    val timing = if (posted != null && (operation == "input-validate" ||
                        operation == "input-dispatch" || operation == "native-tap")) {
                        if (operation != "input-validate") delayedValidationPostedAt = null
                        " (+${SystemClock.uptimeMillis() - posted}ms from validate post)"
                    } else ""
                    val stage = "$operation=$status$timing"
                    if (stages.lastOrNull() != stage) {
                        if (stages.size == 32) stages.removeFirst()
                        stages.addLast(stage)
                    }
                }
            }
        }

        override fun toString(): String = stages.joinToString(", ")
    }

    private val allowRead = DriveGuard {
        CompletableFuture.completedFuture(object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() = Unit
        })
    }

    /** Run the seat's guarded publication against the already-owned loopback session. */
    fun auditedRead(
        browser: GeckoDriveBrowser,
        request: PageRead = PageRead(PageScope.PAGE),
        guard: DriveGuard = allowRead,
        screenshot: (Bitmap?) -> Unit = {},
        audit: DriveAudit,
    ): CompletableFuture<MappedPage> {
        val binding = checkNotNull(browser.readBinding())
        return guardedRead(browser, binding, request, guard, screenshot, audit) { true }
    }

    fun auditedTabs(
        browser: GeckoDriveBrowser, runner: StepRunner, guard: DriveGuard = allowRead, audit: DriveAudit,
    ): CompletableFuture<List<DriveTab>> {
        val binding = checkNotNull(browser.readBinding())
        val state = runner.state
        return runner.readTabs(binding.context, { browser.readBinding() == binding }) {
            guardedRead(browser, binding, PageRead(), guard, {}, audit) {
                state === runner.state && runner.canRead(binding.context)
            }.thenApply { it.tabLabel(binding.context.page) }
        }
    }

    /** Cancel in the UI turn after audit, before the map port can acknowledge the publication. */
    fun cancelPublishingCapture(browser: GeckoDriveBrowser, previous: DriveScreenshot): CompletableFuture<Boolean> {
        val binding = checkNotNull(browser.readBinding())
        val result = CompletableFuture<Boolean>()
        var captured: DriveScreenshot? = null
        lateinit var read: CompletableFuture<MappedPage>
        read = guardedRead(browser, binding, PageRead(screenshot = true, publish = true), allowRead, {}, {
            AndroidDriveScheduler().after(0) {
                val next = captured
                val cancelled = read.cancel(false)
                result.complete(cancelled && next != null && next !== previous && next.pixels.isRecycled &&
                    browser.screenshots.get(next.ref) == null && browser.screenshots.latest(binding.context.tabId) === previous &&
                    !previous.pixels.isRecycled)
            }
        }, { captured = it.visual }) { true }
        return result
    }

    private fun guardedRead(
        browser: GeckoDriveBrowser, binding: GeckoDriveBrowser.ReadBinding, request: PageRead, guard: DriveGuard,
        screenshot: (Bitmap?) -> Unit, audit: DriveAudit, captured: (MappedPage) -> Unit = {}, authorized: () -> Boolean,
    ): CompletableFuture<MappedPage> {
        val scheduler = AndroidDriveScheduler()
        val ui = Executor { task -> scheduler.dispatch(task::run) }
        val reply = browser.readReply(binding, request, authorized)
        var lease: GuardLease? = null
        var page: MappedPage? = null
        fun current() = browser.readBinding() == binding && authorized()
        fun publish(publication: PageMapper.ReadPublication?) {
            val verified = publication?.takeIf { current() }
            if (verified == null) runCatching { lease?.cancel() }
            runCatching {
                if (request.publish) {
                    browser.watchPublication(reply, page)
                    audit.completeMapRead(binding.context, page, verified, reply, publish = browser::publishedPage)
                } else audit.completeMapRead(binding.context, page, verified, reply)
            }
        }
        try {
            guard.arm(binding.context).thenComposeAsync<PageMapper.ReadPublication?>({ armed ->
                lease = armed
                if (armed == null || !current()) CompletableFuture.completedFuture(null)
                else browser.read(binding, request).thenCompose { loaded ->
                    page = loaded
                    captured(loaded)
                    screenshot(loaded.screenshot)
                    browser.validateReadAfterGuard(binding, loaded, armed, ::current)
                }
            }, ui).whenCompleteAsync({ publication, failure ->
                publish(publication.takeIf { failure == null })
            }, ui)
        } catch (_: RuntimeException) {
            publish(null)
        }
        return reply
    }

    fun readTabs(runner: StepRunner, tab: String, page: URI, bound: () -> Boolean, read: () -> CompletableFuture<String>) =
        runner.readTabs(StepContext(DriveStep.ReadMap, tab, page), bound, read)
}
