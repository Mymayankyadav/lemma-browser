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
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import java.net.URI
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.isWebUri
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

/** UI-thread boundary between an owned Drive seat, its isolated classifier, and Android. */
internal class DrivePaymentBoundary(
    private val activity: Activity,
    private val view: DriveGeckoView,
    private val scheduler: DriveScheduler,
    private val network: NetworkGuard,
    private val isDriving: () -> Boolean,
    private val onPromptChanged: () -> Unit,
    private val onAttributionFailure: () -> Unit,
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

    private data class Touch(val document: Document, val downTime: Long, val x: Float, val y: Float)
    private class Tap(val document: Document, val upTime: Long, val x: Float, val y: Float) {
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
    private var departure: Any? = null
    private var ownerTab: Tab? = null
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private val power = activity.getSystemService(PowerManager::class.java)
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    var prompt: PaymentPrompt? = null
        private set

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
        session.navigationDelegate = object : GeckoSession.NavigationDelegate by navigation {
            override fun onLocationChange(
                session: GeckoSession, url: String?, perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                tab.page = webUri(url)
                navigation.onLocationChange(session, url, perms, hasUserGesture)
            }

            override fun onLoadRequest(
                session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest,
            ) = paymentNavigation(tab, request) ?: navigation.onLoadRequest(session, request)

            override fun onSubframeLoadRequest(
                session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest,
            ) = paymentNavigation(tab, request) ?: navigation.onSubframeLoadRequest(session, request)

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                traceGesture("new target payment=${PaymentLink.isPayment(uri)}")
                if (denyPayment(tab, uri) != null) return null
                return navigation.onNewSession(session, uri)
            }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                traceGesture("error ${error.code} payment=${uri?.let(PaymentLink::isPayment)} tap=${currentTap(tab.document) != null}")
                return navigation.onLoadError(session, uri, error)
            }
        }
        val progress = checkNotNull(session.progressDelegate)
        session.progressDelegate = object : GeckoSession.ProgressDelegate by progress {
            override fun onPageStart(session: GeckoSession, url: String) {
                val previous = tab.document
                tab.page = webUri(url)
                provenance.visit(tab.provenance, tab.page)
                tab.document = Document().apply { protected = tab.provenance.restricted }
                refreshAmount(tab)
                retire(previous)
                progress.onPageStart(session, url)
            }
        }
    }

    private fun paymentNavigation(tab: Tab, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
        traceGesture("request payment=${PaymentLink.isPayment(request.uri)}")
        val denied = denyPayment(tab, request.uri) ?: return null
        val physical = if (selected === tab) currentTap(tab.document) else null
        traceGesture("navigation tap=${physical != null} gesture=${request.hasUserGesture} direct=${request.isDirectNavigation} redirect=${request.isRedirect}")
        if (physical != null && request.hasUserGesture && !request.isDirectNavigation && !request.isRedirect) {
            val trigger = documentUri(request.triggerUri, top = false)
            val destination = PaymentLink.appData(request.uri)
            traceGesture("navigation source=${trigger != null} link=${destination != null} matched=${physical.source == trigger}")
            if (trigger != null && destination != null) {
                if (physical.source == trigger) launch(physical, destination)
                // Native load and isolated content messages can arrive in either order.
                else if (physical.source == null && physical.navigation == null) physical.navigation = trigger to destination
            }
        }
        return denied
    }

    private fun denyPayment(tab: Tab, uri: String): GeckoResult<AllowOrDeny>? {
        if (network.isPaymentGateway(uri)) {
            if (network.reportPaymentDenial("payment-gateway")) markGateway(tab)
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
        for (tab in tabs.values.toList()) {
            for (port in tab.document.ports.keys.toList()) sendMode(tab, port)
        }
    }

    private fun sendMode(tab: Tab, port: WebExtension.Port) {
        val mode = when {
            prompt != null && ownerTab === tab && selected === tab && !isDriving() -> "owner"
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

    fun gatewayRequest(networkId: Int, origin: String?) {
        if (closed || stopped) return
        if (networkId == -1) {
            markWorkerGateway(origin)
            return
        }
        val tab = tabForNetworkId(networkId)
        if (tab != null) markGateway(tab)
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
    }

    private fun markGateway(tab: Tab, showAmount: Boolean = true) {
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
        offer(tab, explicitAttempt = true)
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
        if (ownerTab !== tab || selected !== tab) return
        val amount = visibleAmount(tab).takeIf { shown.site == tab.page?.host }
        if (amount != shown.amount) {
            prompt = shown.copy(amount = amount)
            onPromptChanged()
        }
    }

    private fun offer(tab: Tab, explicitAttempt: Boolean = false, fallbackSite: String? = null) {
        if (closed || stopped) return
        val document = tab.document
        if (prompt != null) {
            refreshAmount(tab)
            return
        }
        val site = tab.page?.host ?: fallbackSite ?: return
        if (!isDriving() || document.handedBack && !explicitAttempt) return
        document.protected = true
        provenance.protect(tab.provenance, tab.page)
        document.handedBack = false
        ownerTab = tab
        prompt = PaymentPrompt(site, visibleAmount(tab).takeIf { selected === tab })
        onPromptChanged()
        handover.onStatus(PaymentStatus.YOUR_TURN)
    }

    fun resolve(choice: PaymentStatus) {
        check(choice != PaymentStatus.YOUR_TURN)
        if (prompt == null) return
        ownerTab?.document?.handedBack = true
        ownerTab = null
        prompt = null
        revokeTouch()
        updateMode()
        handover.onStatus(choice)
    }

    fun stop() {
        stopped = true
        prompt = null
        ownerTab = null
        opening = null
        departure = null
        pendingGateways.clear()
        tabs.values.toList().forEach { it.waitingForNetwork?.complete(false) }
        revokeTouch()
        updateMode()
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

    fun beginStep(step: DriveStep): (Boolean) -> Unit = when (step) {
        is DriveStep.OpenTab -> {
            val attached = Opening(selected, step.uri)
            opening = attached
            val finish: (Boolean) -> Unit = { applied -> finishOpening(attached, applied) }
            finish
        }
        is DriveStep.Navigate -> beginDeparture(step.uri)
        else -> { _ -> }
    }

    private fun finishOpening(pending: Opening, applied: Boolean) {
        if (opening !== pending) return
        opening = null
        val checkout = pending.checkout ?: return
        if (!pending.gatewayAmountTrusted) checkout.document.gatewayAmountTrusted = false
        if ((applied && selected === checkout) || pending.gateway) {
            offer(checkout, explicitAttempt = pending.gateway, fallbackSite = pending.destination.host)
        }
    }

    private fun beginDeparture(uri: URI): (Boolean) -> Unit {
        val tab = selected?.takeIf(::privacyRestricted) ?: return { _ -> }
        provenance.protect(tab.provenance, tab.page)
        provenance.beginDeparture(tab.provenance, uri)
        val departing = Any()
        departure = departing
        return finish@{ applied ->
            if (departure !== departing) return@finish
            departure = null
            provenance.finishDeparture(tab.provenance, tab.page, applied && selected === tab && prompt == null)
            tab.document.protected = tab.provenance.restricted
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
            traceGesture("touch ${event.actionMasked} refused owner=${ownerAvailable()} source=${event.source} flags=${event.flags}")
            touch = null
            tap = null
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                traceGesture("touch down ${event.x},${event.y}")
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
                traceGesture("touch up ${event.x},${event.y} down=${down != null} age=${event.eventTime - event.downTime}")
                if (down != null && down.document === document && down.downTime == event.downTime &&
                    event.eventTime - down.downTime in 0..ViewConfiguration.getLongPressTimeout().toLong() &&
                    near(down.x, down.y, event.x, event.y)
                ) {
                    val physical = Tap(document, event.eventTime, event.x, event.y)
                    tap = physical
                    traceGesture("tap armed")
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
        traceGesture("content ${message.optString("type")} tap=${currentTap(document) != null}")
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
        traceGesture("point ${point[0]},${point[1]} compared with ${physical.x},${physical.y}")
        return near(physical.x, physical.y, point[0], point[1])
    }

    private fun launch(physical: Tap, uri: URI) {
        if (currentTap(physical.document) !== physical) return
        tap = null
        traceGesture("chooser requested")
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(uri.toASCIIString())).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            activity.startActivity(Intent.createChooser(open, "Choose a payment app"))
        } catch (_: ActivityNotFoundException) {
            // The page remains in the owner's hands if a chooser is unavailable.
        } catch (_: SecurityException) {
            // A system policy can disallow the chooser.
        }
    }

    private fun traceGesture(stage: String) {
        if (selected?.page?.host == "127.0.0.1" && activity.applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.d("LemmaB24Gesture", stage)
    }

    private fun near(x: Float, y: Float, otherX: Float, otherY: Float): Boolean =
        kotlin.math.abs(x - otherX) <= slop && kotlin.math.abs(y - otherY) <= slop

    private fun ownerAvailable() = !closed && !stopped && !isDriving() && prompt != null && ownerTab === selected &&
        activity.hasWindowFocus() &&
        power.isInteractive && !keyguard.isKeyguardLocked &&
        !activity.isFinishing && !activity.isDestroyed && !activity.isInPictureInPictureMode && view.isShown

    private fun retire(document: Document) {
        for ((port, probe) in document.ports.toMap()) {
            document.ports.remove(port)
            probe.complete()
            runCatching { port.disconnect() }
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

    private companion object {
        const val APP = "lemma.payment"
        const val TAP_WINDOW_MS = 600L
    }
}
