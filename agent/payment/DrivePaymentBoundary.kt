// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.payment

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Matrix
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.json.JSONObject
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.isWebUri
import org.lemma.browser.agent.requestPeerClose
import org.lemma.browser.core.retireWithDocument
import org.lemma.browser.guard.NetworkGuard
import org.json.JSONArray
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError

internal fun interface PaymentReadProof {
    fun verify(): CompletableFuture<Boolean>
}

internal fun paymentBrowser(browser: DriveBrowser, payment: () -> DrivePaymentBoundary?): DriveBrowser =
    object : DriveBrowser by browser {
        override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
            payment()?.allowStep(step)?.thenCompose { allowed ->
                if (allowed) browser.prepare(step) else CompletableFuture.completedFuture(null)
            } ?: CompletableFuture.completedFuture(null)

        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
            val boundary = payment() ?: return CompletableFuture.completedFuture(false)
            val action = step.context.step
            val finishPayment = boundary.beginStep(action)
            val performed = try {
                browser.perform(step) { stillAuthorized() && boundary.canComplete(action) }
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

/** UI-thread boundary between an owned Drive seat, its isolated classifier, and Android. */
internal class DrivePaymentBoundary(
    private val activity: Activity,
    private val view: DriveGeckoView,
    private val scheduler: DriveScheduler,
    private val network: NetworkGuard,
    private val isDriving: () -> Boolean,
    private val onPromptChanged: () -> Unit,
    private val onAttributionFailure: () -> Unit,
    private val stepAudit: PaymentStepAudit,
    private val handover: PaymentHandover,
) : AutoCloseable {
    private class Document {
        val ports = linkedMapOf<WebExtension.Port, Probe>()
        var protected = false
        var coverageLost = false
        var gateway = false
        var gatewayAmountTrusted = true
        var handedBack = false
    }

    private class Tab {
        var page: URI? = null
        var document = Document()
        val provenance = PaymentProvenance.Tab()
        var networkId: Int? = null
        var waitingForNetwork: CompletableFuture<Boolean>? = null
    }

    private class Probe(val top: Boolean) {
        var payment = false
        var amount: String? = null
        var ambiguous = false
        var request = 0
        var stepAttempt = false
        var reply: CompletableFuture<Long?>? = null
        var deadline: AutoCloseable? = null

        fun complete(revision: Long? = null) {
            deadline?.close()
            deadline = null
            val waiting = reply
            reply = null
            waiting?.complete(revision)
        }
    }

    private class Opening(val source: Tab?, val destination: URI) {
        var checkout: Tab? = null
        var gateway = false
        var gatewayAmountTrusted = true
    }

    private class NavigationAttempt(val tab: Tab, val destination: URI)

    private class Checkout(val tab: Tab, val notice: PaymentNotice, var retry: URI?) {
        var navigation: GatewayNavigation? = null
        var hosted: URI? = null
    }

    private class GatewayNavigation(val started: Long, var retryStart: URI? = null) {
        var admitted: URI? = null
    }

    private data class Touch(val document: Document, val downTime: Long, val x: Float, val y: Float)
    private class Tap(val document: Document, val page: URI?, val upTime: Long, val x: Float, val y: Float) {
        var source: URI? = null
        var navigation: Pair<URI, URI>? = null
    }

    private val tabs = linkedMapOf<GeckoSession, Tab>()
    private val pendingGateways = PendingGatewayNotices()
    private val provenance = PaymentProvenance()
    private val extension get() = network.extension
    private var nextRequest = 0
    private var closed = false
    private var stopped = false
    private var touch: Touch? = null
    private var tap: Tap? = null
    private var opening: Opening? = null
    private var navigating: NavigationAttempt? = null
    private var checkout: Checkout? = null
    private val ownerTab get() = checkout?.tab
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private val power = activity.getSystemService(PowerManager::class.java)
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    var prompt: PaymentPrompt? = null
        private set
    val publishedStatus get() = PaymentStatus.YOUR_TURN.takeIf { publishedCheckout() != null }

    private val selected get() = tabs[view.session]

    fun touchSurface() = object : FrameLayout(activity) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            observeTouch(event)
            return super.dispatchTouchEvent(event)
        }
    }

    fun bind(session: GeckoSession) {
        tabs.keys.filterNot { it.isOpen }.forEach { old ->
            tabs.remove(old)?.let { tab ->
                retire(tab.document)
                tab.waitingForNetwork?.complete(false)
            }
            // The closed session stays reachable from Gecko; do not leave this guard (and its activity) on it.
            old.webExtensionController.setMessageDelegate(extension, null, APP)
        }
        if (!hasUnboundTab()) pendingGateways.clear()
        val tab = Tab()
        tabs[session] = tab
        session.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                val sender = port.sender
                if (closed || sender.session !== session || sender.webExtension.id != extension.id ||
                    sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
                    documentUri(sender.url, sender.isTopLevel) == null
                ) {
                    port.disconnect()
                    return
                }
                attach(tab, port, sender.isTopLevel)
            }
        }, APP)
        val navigation = checkNotNull(session.navigationDelegate)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession, url: String?, perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                tab.page = webUri(url)
                publishedCheckout()?.takeIf { it.tab === tab }?.let { current ->
                    val committed = tab.page?.let(::withoutFragment)
                    val admitted = recentNavigation(current)?.admitted
                    if (admitted != null && admitted == committed) {
                        current.hosted = admitted
                        current.navigation = null
                    } else if (current.hosted != committed) current.hosted = null
                }
                refreshAmount(tab)
                navigation.onLocationChange(session, url, perms, hasUserGesture)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) =
                navigation.onCanGoBack(session, canGoBack)

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) =
                navigation.onCanGoForward(session, canGoForward)

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError) =
                navigation.onLoadError(session, uri, error)

            override fun onLoadRequest(
                session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                val (path, destination) = trackOwnerNavigation(tab, request)
                    ?: return paymentNavigation(tab, request, topLevel = true) ?: navigation.onLoadRequest(session, request)
                val approval = navigation.onLoadRequest(session, request) ?: return GeckoResult.deny()
                return approval.map { decision ->
                    val current = publishedCheckout()
                    if (decision == AllowOrDeny.ALLOW && current != null && ownerAvailable(tab) &&
                        recentNavigation(current) === path
                    ) {
                        path.admitted = destination
                        AllowOrDeny.ALLOW
                    } else AllowOrDeny.DENY
                }
            }

            override fun onSubframeLoadRequest(
                session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest,
            ) = paymentNavigation(tab, request) ?: navigation.onSubframeLoadRequest(session, request)

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (denyPayment(tab, uri) != null) return null
                return navigation.onNewSession(session, uri)
            }
        }
        val progress = checkNotNull(session.progressDelegate)
        // Kotlin delegation does not forward GeckoView's Java default methods.
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (PaymentLink.isPayment(url)) {
                    // Gecko can report the external channel's start before asking whether to load it.
                    // The checkout document still owns the tap until that navigation is refused.
                    detect(tab)
                } else {
                    val previous = tab.document
                    tab.page = webUri(url)
                    provenance.visit(tab.provenance, tab.page)
                    tab.document = Document().apply {
                        protected = tab.provenance.restricted
                        gateway = publishedCheckout()?.tab === tab && network.isPaymentGateway(url)
                    }
                    refreshAmount(tab)
                    retire(previous)
                }
                progress.onPageStart(session, url)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) = progress.onPageStop(session, success)

            override fun onProgressChange(session: GeckoSession, value: Int) = progress.onProgressChange(session, value)

            override fun onSecurityChange(session: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation) =
                progress.onSecurityChange(session, info)

            override fun onSessionStateChange(session: GeckoSession, state: GeckoSession.SessionState) =
                progress.onSessionStateChange(session, state)
        }
    }

    private fun paymentNavigation(
        tab: Tab, request: GeckoSession.NavigationDelegate.LoadRequest, topLevel: Boolean = false,
    ): GeckoResult<AllowOrDeny>? {
        val denied = denyPayment(tab, request.uri, topLevel) ?: return null
        val physical = if (selected === tab) currentTap(tab.document) else null
        if (physical != null && request.hasUserGesture && !request.isDirectNavigation && !request.isRedirect) {
            val trigger = documentUri(request.triggerUri, top = false)
            val destination = PaymentLink.appData(request.uri)
            if (trigger != null && destination != null) {
                if (physical.source == trigger) launch(physical, destination)
                // Native load and isolated content messages can arrive in either order.
                else if (physical.source == null && physical.navigation == null) physical.navigation = trigger to destination
            }
        }
        return denied
    }

    private fun trackOwnerNavigation(
        tab: Tab, request: GeckoSession.NavigationDelegate.LoadRequest,
    ): Pair<GatewayNavigation, URI>? {
        val destination = webUri(request.uri)?.let(::withoutFragment) ?: return null
        val current = publishedCheckout()?.takeIf { it.tab === tab && ownerAvailable(tab) } ?: return null
        if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW || tab.networkId == null) return null
        val previous = recentNavigation(current)
        val physical = tap
        val now = SystemClock.uptimeMillis()
        val path = when {
            request.isDirectNavigation -> previous?.takeIf { it.retryStart == destination }?.apply { retryStart = null }
            request.isRedirect -> previous?.takeIf { it.retryStart == null }?.let { GatewayNavigation(it.started) }
            request.hasUserGesture && physical?.page != null && now - physical.upTime in 0..TAP_WINDOW_MS &&
                documentUri(request.triggerUri, top = true)?.let(::withoutFragment) == withoutFragment(physical.page) -> {
                tap = null
                GatewayNavigation(now)
            }
            else -> null
        }
        current.navigation = path
        current.hosted = null
        // The network guard must wait for the underlying navigation delegate's approval.
        path?.admitted = null
        return path?.takeIf { network.isPaymentGateway(request.uri) }?.let { it to destination }
    }

    private fun recentNavigation(current: Checkout): GatewayNavigation? = current.navigation?.takeIf {
        SystemClock.uptimeMillis() - it.started in 0..GATEWAY_NAVIGATION_MS
    }

    private fun denyPayment(tab: Tab, uri: String, topLevel: Boolean = false): GeckoResult<AllowOrDeny>? {
        if (network.isPaymentGateway(uri)) {
            if (network.reportPaymentDenial("payment-gateway")) markGateway(tab, topLevel = topLevel)
            return GeckoResult.deny()
        }
        if (!PaymentLink.isPayment(uri)) return null
        detect(tab)
        return GeckoResult.deny()
    }

    private fun attach(tab: Tab, port: WebExtension.Port, top: Boolean) {
        val document = tab.document
        if (document.ports.size >= 32) {
            document.coverageLost = true
            port.disconnect()
            return
        }
        val probe = Probe(top)
        document.ports[port] = probe
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, source: WebExtension.Port) {
                if (closed || source !== port || tab.document !== document || port !in document.ports ||
                    message !is JSONObject
                ) return
                val amount = PaymentPrompt.visibleAmount(message.opt("amount") as? String)
                when (message.optString("type")) {
                    "page", "scan" -> {
                        val scan = message.optString("type") == "scan"
                        if (scan && (probe.reply == null || probe.request != message.optInt("id"))) return
                        val payment = message.optBoolean("payment")
                        probe.payment = payment
                        probe.amount = amount.takeIf { payment }
                        probe.ambiguous = payment && message.optBoolean("ambiguous")
                        if (payment) detect(tab, explicitAttempt = scan && probe.stepAttempt)
                        else {
                            if (message.optBoolean("receipt")) {
                                document.protected = true
                                provenance.protect(tab.provenance, tab.page)
                            }
                            if (!document.gateway && document.ports.values.none(Probe::payment)) document.handedBack = false
                            refreshAmount(tab)
                        }
                        if (scan) {
                            val revision = message.optLong("revision", -1)
                            probe.complete(revision.takeIf {
                                it >= 0 && !payment && !document.protected && message.opt("private") == false
                            })
                        }
                    }
                    "owner-tap", "owner-activation" ->
                        if (selected === tab) acceptOwnerClick(document, port, top, message)
                    "tab" -> bindNetworkId(tab, message.optInt("tabId", -1))
                }
            }

            override fun onDisconnect(source: WebExtension.Port) {
                if (source === port) {
                    document.ports.remove(port)?.complete()
                    refreshAmount(tab)
                }
            }
        })
        sendMode(tab, port)
    }

    fun updateMode() {
        network.paymentOwnerTab(publishedCheckout()?.tab?.networkId)
        for (tab in tabs.values.toList()) {
            for (port in tab.document.ports.keys.toList()) sendMode(tab, port)
        }
    }

    private fun sendMode(tab: Tab, port: WebExtension.Port) {
        val mode = when {
            publishedCheckout()?.tab === tab -> "owner"
            isDriving() -> "driving"
            else -> "observing"
        }
        val gatewayCheckout = mode == "owner" && port.sender.isTopLevel &&
            tab.document.gateway && tab.document.gatewayAmountTrusted
        runCatching {
            port.postMessage(JSONObject().put("type", "mode").put("mode", mode)
                .put("gatewayCheckout", gatewayCheckout)
                .put("gatewayHosts", JSONArray(network.gatewayHosts().toList())))
        }
    }

    fun gatewayRequest(networkId: Int, origin: String?, topLevel: Boolean) {
        if (closed || stopped) return
        if (networkId == -1) {
            markWorkerGateway(origin)
            return
        }
        val tab = tabForNetworkId(networkId)
        if (tab != null) markGateway(tab, topLevel = topLevel)
        else if (hasUnboundTab() && !pendingGateways.remember(networkId)) onAttributionFailure()
    }

    private fun markWorkerGateway(origin: String?) {
        val current = selected ?: return
        val initiator = paymentOrigin(webUri(origin))
        val matching = if (initiator == null) emptyList() else tabs.entries
            .filter { (session, tab) -> session.isOpen && (paymentOrigin(tab.page) == initiator ||
                tab.document.ports.keys.any { paymentOrigin(webUri(it.sender.url)) == initiator }) }
            .map { it.value }
        val known = matching.singleOrNull()
        if (known != null) markGateway(known)
        else if (isDriving() && (matching.isEmpty() || current in matching)) {
            // A worker denial fences the active seat even without an exact checkout match.
            markGateway(current, showAmount = false)
        }
    }

    private fun tabForNetworkId(id: Int): Tab? =
        tabs.entries.singleOrNull { it.key.isOpen && it.value.networkId == id }?.value

    private fun hasUnboundTab(): Boolean = tabs.any { (session, tab) -> session.isOpen && tab.networkId == null }

    private fun bindNetworkId(tab: Tab, id: Int) {
        if (stopped || id < 0 || tab.networkId != null || tabForNetworkId(id) != null) return
        tab.networkId = id
        if (pendingGateways.take(id)) markGateway(tab)
        tab.waitingForNetwork?.complete(!stopped)
        if (!hasUnboundTab()) pendingGateways.clear()
        if (publishedCheckout()?.tab === tab) {
            network.paymentOwnerTab(id)
            refreshAmount(tab)
        }
    }

    private fun markGateway(tab: Tab, showAmount: Boolean = true, topLevel: Boolean = false) {
        tab.document.gateway = true
        if (!showAmount) tab.document.gatewayAmountTrusted = false
        tab.document.protected = true
        provenance.protect(tab.provenance, tab.page)
        if (selected !== tab) return
        val pending = opening
        if (pending != null && tab !== pending.source) {
            pending.checkout = tab
            pending.gateway = true
            if (!showAmount) pending.gatewayAmountTrusted = false
            return
        }
        val retry = navigating?.takeIf { topLevel && it.tab === tab }?.destination
        offer(tab, explicitAttempt = true, retry = retry)
        if (ownerTab === tab) {
            tab.document.ports.keys.firstOrNull { it.sender.isTopLevel }?.let { sendMode(tab, it) }
        }
    }

    fun refusePaymentRequest() {
        selected?.let { detect(it, explicitAttempt = true) }
    }

    private fun detect(tab: Tab, explicitAttempt: Boolean = false) {
        tab.document.protected = true
        provenance.protect(tab.provenance, tab.page)
        if (closed || stopped || selected !== tab) return
        val pending = opening
        if (pending != null && tab !== pending.source) {
            // Pausing before Gecko finishes attaching this tab would discard the owner's checkout.
            pending.checkout = tab
            return
        }
        offer(tab, explicitAttempt)
    }

    private fun visibleAmount(tab: Tab): String? {
        if (!tab.document.gatewayAmountTrusted) return null
        val probes = tab.document.ports.values
        return if (probes.any { it.ambiguous }) null
        else probes.mapNotNull { it.amount }.distinctBy { PaymentPrompt.amountKey(it) }.singleOrNull()
    }

    private fun refreshAmount(tab: Tab) {
        val shown = prompt ?: return
        val current = checkout?.takeIf { it.tab === tab && selected === tab } ?: return
        val site = tab.page?.host.takeIf { current.retry == null } ?: shown.site
        val hasCurrentPage = current.retry == null && tab.document.ports.keys.any { port ->
            port.sender.isTopLevel && webUri(port.sender.url)?.host == site
        }
        val amount = if (hasCurrentPage) visibleAmount(tab) else null
        val updated = PaymentPrompt(site, amount, current.retry != null && current.notice.published && tab.networkId != null)
        if (updated != shown) {
            prompt = updated
            onPromptChanged()
        }
    }

    private fun offer(tab: Tab, explicitAttempt: Boolean = false, retry: URI? = null) {
        if (closed || stopped || selected !== tab || view.session?.isOpen != true) return
        val document = tab.document
        if (prompt != null) {
            refreshAmount(tab)
            return
        }
        val site = retry?.host ?: tab.page?.host ?: return
        if (!isDriving() || document.handedBack && !explicitAttempt) return
        document.protected = true
        provenance.protect(tab.provenance, tab.page)
        document.handedBack = false
        val current = Checkout(tab, PaymentNotice(stepAudit.settled, handover), retry)
        checkout = current
        prompt = PaymentPrompt(site, if (retry == null) visibleAmount(tab) else null)
        onPromptChanged()
        current.notice.publish({ checkout === current && ownsCheckout(tab) }) {
            updateMode()
            refreshAmount(tab)
        }
    }

    fun resolve(choice: PaymentStatus) {
        check(choice != PaymentStatus.YOUR_TURN)
        val current = checkout ?: return
        current.tab.document.handedBack = true
        checkout = null
        prompt = null
        revokeTouch()
        updateMode()
        current.notice.resolve(choice)
    }

    fun stop() {
        stopped = true
        prompt = null
        checkout = null
        opening = null
        navigating = null
        pendingGateways.clear()
        tabs.values.toList().forEach { it.waitingForNetwork?.complete(false) }
        revokeTouch()
        updateMode()
    }

    fun retryCheckout() {
        val current = publishedCheckout() ?: return
        val retry = current.retry ?: return
        val session = view.session ?: return
        if (!ownerAvailable(current.tab) || current.tab.networkId == null) return
        current.retry = null
        current.navigation = GatewayNavigation(SystemClock.uptimeMillis(), withoutFragment(retry))
        session.loadUri(retry.toASCIIString())
        refreshAmount(current.tab)
    }

    fun ownerGateway(tabId: Int, rawUrl: String, source: String?): Any? {
        val current = publishedCheckout()?.takeIf {
            it.tab.networkId == tabId && ownerAvailable(it.tab)
        } ?: return null
        val url = webUri(rawUrl) ?: return null
        return if (source == null) {
            recentNavigation(current)?.takeIf { it.admitted == withoutFragment(url) }
        } else {
            val from = paymentOrigin(webUri(source)) ?: return null
            // Gecko can request a document's styles before its location reaches Android.
            val checkoutPage = current.hosted ?: recentNavigation(current)?.admitted
            checkoutPage?.takeIf { paymentOrigin(it) == from && paymentOrigin(url) == from }
        }
    }

    fun revokeTouch() {
        touch = null
        tap = null
    }

    fun allowStep(step: DriveStep): CompletableFuture<Boolean> {
        if (PaymentLink.refusedByRunner(step)) {
            refusePaymentRequest()
            return CompletableFuture.completedFuture(false)
        }
        val target = when (step) {
            is DriveStep.Navigate -> step.uri
            is DriveStep.OpenTab -> step.uri
            else -> null
        }
        if (target != null && network.isPaymentGateway(target.toString())) {
            if (network.reportPaymentDenial("payment-gateway")) selected?.let(::markGateway)
            return CompletableFuture.completedFuture(false)
        }
        val tab = selected
        if (tab != null && privacyRestricted(tab) && step.inEscapeSteps()) return CompletableFuture.completedFuture(true)
        return snapshot(reader = false, stepAttempt = true).thenApply { it != null }
    }

    private fun privacyRestricted(tab: Tab) = tab.document.protected || provenance.restricted(tab.provenance, tab.page)

    fun canRead(): Boolean = !stopped && prompt == null && selected?.let {
        !privacyRestricted(it) && !it.document.coverageLost
    } == true

    /** Gecko can finish the merchant channel after we have refused its gateway redirect. */
    fun canComplete(step: DriveStep): Boolean = step !is DriveStep.OpenTab || opening?.gateway != true

    fun beginStep(step: DriveStep): (Boolean) -> Unit = when (step) {
        is DriveStep.OpenTab -> {
            val attached = Opening(selected, step.uri)
            opening = attached
            val finish: (Boolean) -> Unit = { applied -> finishOpening(attached, applied) }
            finish
        }
        is DriveStep.Navigate -> beginNavigation(step.uri)
        else -> { _ -> }
    }

    private fun finishOpening(pending: Opening, applied: Boolean) {
        if (opening !== pending) return
        opening = null
        val opened = pending.checkout ?: return
        if (applied && selected === opened) {
            if (!pending.gatewayAmountTrusted) opened.document.gatewayAmountTrusted = false
            offer(opened, explicitAttempt = pending.gateway, retry = pending.destination.takeIf { pending.gateway })
        } else if (pending.gateway && selected === pending.source) {
            pending.source?.let { offer(it, explicitAttempt = true, retry = pending.destination) }
        }
    }

    private fun beginNavigation(uri: URI): (Boolean) -> Unit {
        val tab = selected ?: return { _ -> }
        val wasRestricted = privacyRestricted(tab)
        if (wasRestricted) {
            provenance.protect(tab.provenance, tab.page)
            provenance.beginDeparture(tab.provenance, uri)
        }
        val attempt = NavigationAttempt(tab, uri)
        navigating = attempt
        return finish@{ applied ->
            if (navigating !== attempt) return@finish
            navigating = null
            if (wasRestricted) {
                provenance.finishDeparture(tab.provenance, tab.page, applied && selected === tab && prompt == null)
                tab.document.protected = tab.provenance.restricted
            }
        }
    }

    fun confirmStep(step: DriveStep): CompletableFuture<Boolean> =
        if (step is DriveStep.CloseTab && selected?.let(::privacyRestricted) == true) CompletableFuture.completedFuture(true)
        else inspect()

    /** Ask the isolated document again at the action/read boundary, even with no mutation notice. */
    fun inspect(): CompletableFuture<Boolean> = snapshot(reader = false).thenApply { it != null }

    fun beginRead(): CompletableFuture<PaymentReadProof?> = snapshot(reader = true).thenApply { before ->
        before?.let { PaymentReadProof { snapshot(reader = true).thenApply { after -> after == before } } }
    }

    private fun snapshot(reader: Boolean, stepAttempt: Boolean = false): CompletableFuture<Map<WebExtension.Port, Long>?> {
        val tab = selected ?: return CompletableFuture.completedFuture(null)
        val document = tab.document
        if (stopped || prompt != null) return CompletableFuture.completedFuture(null)
        if (tab.networkId == null) return awaitNetworkBinding(tab).thenCompose { bound ->
            if (bound && selected === tab && tab.document === document) snapshot(reader, stepAttempt)
            else CompletableFuture.completedFuture(null)
        }
        val ports = document.ports.toMap()
        if (document.gateway && (!document.handedBack || stepAttempt) && prompt == null) offer(tab, explicitAttempt = true)
        if (prompt != null || document.coverageLost || ports.values.none(Probe::top)) {
            return CompletableFuture.completedFuture(null)
        }
        val replies = ports.mapValues { (port, probe) -> scan(port, probe, reader = reader, stepAttempt = stepAttempt) }
        return CompletableFuture.allOf(*replies.values.toTypedArray()).thenApply {
            if (selected !== tab || tab.document !== document || document.ports != ports || !canRead()) {
                return@thenApply null
            }
            val revisions = mutableMapOf<WebExtension.Port, Long>()
            for ((port, reply) in replies) {
                revisions[port] = reply.getNow(null) ?: return@thenApply null
            }
            revisions
        }
    }

    private fun awaitNetworkBinding(tab: Tab): CompletableFuture<Boolean> {
        tab.waitingForNetwork?.let { return it }
        val result = CompletableFuture<Boolean>()
        tab.waitingForNetwork = result
        val deadline = scheduler.after(2_000) { result.complete(false) }
        result.whenComplete { _, _ ->
            deadline.close()
            tab.waitingForNetwork = null
        }
        return result
    }

    private fun scan(
        port: WebExtension.Port, probe: Probe, reader: Boolean, stepAttempt: Boolean,
    ): CompletableFuture<Long?> {
        probe.complete()
        val reply = CompletableFuture<Long?>()
        val id = ++nextRequest
        probe.request = id
        probe.stepAttempt = stepAttempt
        probe.reply = reply
        probe.deadline = scheduler.after(2_000) { probe.complete() }
        try {
            port.postMessage(JSONObject().put("type", "scan").put("id", id).put("reader", reader))
        } catch (_: RuntimeException) {
            probe.complete()
        }
        return reply
    }

    private fun observeTouch(event: MotionEvent) {
        val document = selected?.document
        if (!ownerAvailable() || document == null || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
            event.pointerCount != 1 ||
            event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
        ) {
            touch = null
            tap = null
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tap = null
                touch = Touch(document, event.downTime, event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val down = touch ?: return
                if (!near(down.x, down.y, event.x, event.y)) touch = null
            }
            MotionEvent.ACTION_UP -> {
                val down = touch
                touch = null
                if (down != null && down.document === document && down.downTime == event.downTime &&
                    event.eventTime - down.downTime in 0..ViewConfiguration.getLongPressTimeout().toLong() &&
                    near(down.x, down.y, event.x, event.y)
                ) {
                    val physical = Tap(document, selected?.page, event.eventTime, event.x, event.y)
                    tap = physical
                    scheduler.after(TAP_WINDOW_MS) { if (tap === physical) tap = null }
                }
            }
            else -> {
                tap = null
                touch = null
            }
        }
    }

    private fun currentTap(document: Document): Tap? =
        tap?.takeIf { ownerAvailable() && it.document === document &&
            SystemClock.uptimeMillis() - it.upTime in 0..TAP_WINDOW_MS }

    private fun acceptOwnerClick(document: Document, port: WebExtension.Port, top: Boolean, message: JSONObject) {
        val physical = currentTap(document) ?: return
        val source = documentUri(message.opt("document") as? String, top) ?: return
        val sender = documentUri(port.sender.url, top) ?: return
        if (source.scheme != sender.scheme || source.host != sender.host || source.port != sender.port ||
            source.scheme == "about" && source != sender ||
            !matchesTouch(physical, top, message)
        ) return
        if (message.optString("type") == "owner-tap") {
            (message.opt("href") as? String)?.let(PaymentLink::appData)?.let { launch(physical, it) }
        } else if (physical.source == null) {
            physical.source = source
            val navigation = physical.navigation
            if (navigation?.first == source) launch(physical, navigation.second)
        }
    }

    private fun matchesTouch(physical: Tap, top: Boolean, message: JSONObject): Boolean {
        if (!top) {
            val position = IntArray(2).also(view::getLocationOnScreen)
            return near(physical.x + position[0], physical.y + position[1],
                message.optDouble("screenX").toFloat(), message.optDouble("screenY").toFloat())
        }
        val point = floatArrayOf(message.optDouble("x").toFloat(), message.optDouble("y").toFloat())
        val matrix = Matrix()
        view.session?.getClientToSurfaceMatrix(matrix) ?: return false
        matrix.mapPoints(point)
        return near(physical.x, physical.y, point[0], point[1])
    }

    private fun launch(physical: Tap, uri: URI) {
        if (currentTap(physical.document) !== physical) return
        tap = null
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(uri.toASCIIString())).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            activity.startActivity(Intent.createChooser(open, "Choose a payment app"))
        } catch (_: ActivityNotFoundException) {
            // The page remains in the owner's hands if a chooser is unavailable.
        } catch (_: SecurityException) {
            // A system policy can disallow the chooser.
        }
    }

    private fun near(x: Float, y: Float, otherX: Float, otherY: Float): Boolean =
        kotlin.math.abs(x - otherX) <= slop && kotlin.math.abs(y - otherY) <= slop

    private fun ownsCheckout(tab: Tab) = !closed && !stopped && !isDriving() && ownerTab === tab &&
        selected === tab && view.session?.isOpen == true

    private fun publishedCheckout() = checkout?.takeIf { it.notice.published && ownsCheckout(it.tab) }

    private fun ownerAvailable(tab: Tab? = selected) = tab != null && publishedCheckout()?.tab === tab &&
        activity.hasWindowFocus() &&
        power.isInteractive && !keyguard.isKeyguardLocked &&
        !activity.isFinishing && !activity.isDestroyed && !activity.isInPictureInPictureMode && view.isShown

    private fun retire(document: Document) {
        for ((port, probe) in document.ports.toMap()) {
            if (document.ports.remove(port) !== probe) continue
            port.retireWithDocument()
            port.requestPeerClose()
            probe.complete()
        }
    }

    override fun close() {
        closed = true
        stop()
        for ((session, tab) in tabs) {
            retire(tab.document)
            session.webExtensionController.setMessageDelegate(extension, null, APP)
        }
        tabs.clear()
    }

    private fun DriveStep.inEscapeSteps(): Boolean = this is DriveStep.Navigate || this is DriveStep.OpenTab ||
        this is DriveStep.SwitchTab || this is DriveStep.CloseTab

    private fun webUri(value: String?): URI? =
        value?.let { runCatching { URI(it) }.getOrNull() }?.takeIf(URI::isWebUri)

    private fun documentUri(value: String?, top: Boolean): URI? = webUri(value) ?: value?.takeIf {
        !top && it in setOf("about:blank", "about:srcdoc")
    }?.let(URI::create)

    private fun withoutFragment(uri: URI): URI = if (uri.rawFragment == null) uri else URI(uri.toString().substringBefore('#'))

    private companion object {
        const val APP = "lemma.payment"
        const val TAP_WINDOW_MS = 600L
        const val GATEWAY_NAVIGATION_MS = 10_000L
    }
}
