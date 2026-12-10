// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture
import org.lemma.browser.agent.OwnedWriteFence
import org.lemma.browser.agent.RequestEndpoint
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.rules.Decision
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/** The policy passed before release, or the guard decided to cancel. */
enum class NetworkAuditPhase { PRE_RELEASE, DENIAL }

data class NetworkDecision(
    val epoch: String,
    val requestId: String,
    val method: String?,
    val source: String,
    val initiator: String?,
    val destination: String?,
    val phase: NetworkAuditPhase,
    val reason: String,
    val elapsedMs: Long,
)

internal fun navigationDenial(revision: String, reason: String): NetworkDecision = NetworkDecision(
    revision, "navigation-${UUID.randomUUID()}", null, "navigation", null, null,
    NetworkAuditPhase.DENIAL, reason, 0,
)

fun interface NetworkAudit {
    fun record(decision: NetworkDecision)
}

internal class DriveScope(
    val configuration: JSONObject,
    val audit: AuditChannel,
    val observeOwnedHold: ((method: String, source: String, stage: String) -> Unit)? = null,
    val evaluate: (String?, String?, String?) -> GeckoResult<Decision>,
)

/**
 * Guard for a runtime owned by the AI/browser host. The runtime must have no unguarded
 * sessions when guard installation begins. Use this API on the Android main thread.
 */
internal class NetworkGuard private constructor(
    internal val extension: WebExtension,
    private val initialAudit: AuditChannel,
    private val journal: NativeAuditJournal,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    private val handler = Handler(Looper.getMainLooper())
    private var port: WebExtension.Port? = null
    private var registered = false
    private var epoch = 0L
    private var prepared = 0L
    private var workerFetchReady = 0L
    private var activated = 0L
    private var acknowledged = 0L
    private var mode = "stopped"
    private var driveScope: DriveScope? = null
    private var audit = initialAudit
    private val auditCheckpoint = AuditCheckpoint(journal)
    private val auditChannels = linkedMapOf(initialAudit.route to initialAudit)
    private var configuration = JSONObject()
    private var pending: GeckoResult<Unit>? = null
    private var onGuardFailure: (() -> Unit)? = null
    private var onPaymentRequest: ((Int, String?, Boolean) -> Unit)? = null
    private var onOwnerPayment: ((Int, String, String?) -> Any?)? = null
    private var paymentOwnerTabId: Int? = null
    private val watchesPayments get() = mode == "drive" || mode == "watch-payment"
    private var paymentOnly = false
    private var documentAudit: GeckoResult<Unit>? = null
    private var documentRedirect: DocumentRedirect? = null
    private var ownedWrite: OwnedWriteFence? = null
    private val workerFetch = geckoWorkerFetchPreference()
    private val unsavedAudits = ArrayDeque<Pair<String, NetworkDecision>>()
    private val nativeAuditInFlight = mutableSetOf<String>()
    private var nativeAuditScheduled = false
    private val nativeAuditRetry = Runnable {
        nativeAuditScheduled = false
        drainNativeAudits()
    }
    private val timeout = Runnable {
        failPending("Guard configuration timed out")
        onGuardFailure?.invoke()
    }

    init { journal.useImmediateLockAttempts() }

    /** Wait for acknowledgment before granting AI control or issuing a step. */
    internal fun drive(scope: DriveScope): GeckoResult<Unit> =
        configure("drive", JSONObject(scope.configuration.toString()), scope, scope.audit)

    /** Revoke this attachment's release authority while its owner handoff remains visible. */
    internal fun pauseDrive(): GeckoResult<Unit> = configure("stopped")

    internal fun reserveOwnedWrite(
        page: URI, mayOwnWorker: Boolean, expected: RequestEndpoint? = null, requiresPasskey: Boolean = false,
    ): OwnedWriteFence? {
        uiThread()
        val scope = driveScope ?: return null
        val revision = epoch
        if (mode != "drive" || acknowledged != revision || port == null || ownedWrite != null ||
            scope.configuration.opt("ownedWrites") != true ||
            networkOrigin(page.toASCIIString(), WEB_SCHEMES) != scope.configuration.optString("site")) return null
        if (requiresPasskey) {
            val endpoint = expected ?: return null
            val routes = scope.configuration.optJSONArray("guarded") ?: return null
            if ((0 until routes.length()).none { index ->
                val route = routes.optJSONObject(index)
                route != null && route.optString("method") == endpoint.method && route.optString("url") == endpoint.uri.toASCIIString() &&
                    route.optString("action") == "form.submit"
            }) return null
        }
        lateinit var fence: OwnedWriteFence
        lateinit var deadline: Runnable
        fun current() = ownedWrite === fence && driveScope === scope && mode == "drive" &&
            epoch == revision && acknowledged == revision && port != null
        fun evaluate(): CompletableFuture<Boolean> {
            val result = CompletableFuture<Boolean>()
            val timeout = Runnable { result.complete(false) }
            handler.postDelayed(timeout, 600)
            result.whenComplete { _, _ -> handler.removeCallbacks(timeout) }
            try {
                val site = scope.configuration.getString("site")
                scope.evaluate(site, site, "form.submit").accept({ value ->
                    result.complete(current() && value in setOf(Decision.ALLOW, Decision.ASK_EVERY_TIME, Decision.SESSION_ONLY))
                }, { result.complete(false) })
            } catch (_: RuntimeException) { result.complete(false) }
            return result
        }
        fence = OwnedWriteFence(page, mayOwnWorker, ::current, ::evaluate, {
            handler.removeCallbacks(deadline)
            if (ownedWrite === fence) ownedWrite = null
        }, expected, requiresPasskey)
        deadline = Runnable { fence.cancel() }
        ownedWrite = fence
        handler.postDelayed(deadline, 140_000)
        return fence
    }

    internal fun watchPaymentGateways(hosts: Set<String>, sink: AuditChannel = initialAudit): GeckoResult<Unit> {
        check(paymentOnly)
        return configure("watch-payment", JSONObject().put("gatewayHosts", JSONArray(hosts.toList())), auditChannel = sink)
    }

    /** Cancels outstanding holds and parks the network listener. */
    fun stop(): GeckoResult<Unit> {
        uiThread()
        onGuardFailure = null
        return configure("stopped")
    }

    /** Retire the active session on guard failure. Its close path must stop the guard. */
    internal fun watchSession(onFailure: () -> Unit) {
        uiThread()
        check(mode != "stopped" && acknowledged == epoch && port != null && onGuardFailure == null) {
            "The guard has no available session scope"
        }
        onGuardFailure = onFailure
    }

    internal fun document(
        uri: String, audited: GeckoResult<Unit>, sink: AuditChannel,
        redirect: DocumentRedirect? = null, omitCookies: Boolean = false,
    ): GeckoResult<Unit> {
        val policy = JSONObject().put("document", uri)
            .put("redirectRoute", redirect?.route).put("omitCookies", omitCookies)
        return configure("read-document", policy, auditChannel = sink).also {
            documentAudit = audited
            documentRedirect = redirect
        }
    }

    /** Compose with the host navigation delegate before dispatching external URLs. */
    fun navigationDecision(uri: String, sink: AuditChannel): GeckoResult<AllowOrDeny>? {
        uiThread()
        if (networkOrigin(uri.substringBefore('#'), WEB_SCHEMES) != null) return null
        return denyNavigation(sink, "external-navigation")
    }

    fun denyNavigation(sink: AuditChannel, reason: String, revision: String = auditRevision): GeckoResult<AllowOrDeny> {
        reportNavigationDenial(sink, reason, revision)
        return GeckoResult.deny()
    }

    val auditRevision: String get() = epoch.toString()

    internal fun reportNavigationDenial(sink: AuditChannel, reason: String, revision: String = auditRevision) {
        enqueueNativeAudit(sink, navigationDenial(revision, reason))
    }

    /** Persist a redacted payment denial before notifying the Drive seat. */
    internal fun reportPaymentDenial(reason: String): Boolean {
        uiThread()
        val decision = navigationDenial(auditRevision, reason)
        val stored = persistNativeAudit(audit.route, decision, audit)
        stored.receipt.accept({}, {})
        if (!stored.locallySaved) {
            retireSession()
            return false
        }
        return true
    }

    internal fun enqueueNativeAudit(sink: AuditChannel, decision: NetworkDecision) {
        persistNativeAudit(sink.route, decision, sink).receipt.accept({}, {})
    }

    private data class DenialStorage(val locallySaved: Boolean, val receipt: GeckoResult<Unit>)

    private fun persistNativeAudit(route: String, decision: NetworkDecision, sink: AuditChannel?): DenialStorage {
        uiThread()
        if (sink != null) auditChannels[route] = sink
        // Copy to the owner before touching the local journal. A failed first
        // append must not leave the only copy in the guarded process's memory.
        val transfer = try { sink?.stage(decision) } catch (_: RuntimeException) { null }
        val receipt = GeckoResult<Unit>()
        val saved = try {
            journal.append(route, decision)
            true
        } catch (_: RuntimeException) {
            unsavedAudits.addLast(route to decision)
            false
        }
        if (saved) receipt.complete(Unit)
        if (transfer == null) {
            if (!saved) receipt.completeExceptionally(IllegalStateException("Denial storage unavailable"))
        } else transfer.accept({
            unsavedAudits.removeAll { it.first == route && it.second.requestId == decision.requestId }
            try {
                journal.acknowledge(route, decision.requestId)
            } catch (_: RuntimeException) {
                // The owner has the durable copy; a local replay is deduplicated there.
            }
            if (!saved) receipt.complete(Unit)
            scheduleNativeAudits()
        }, {
            if (!saved) receipt.completeExceptionally(IllegalStateException("Denial storage unavailable"))
            scheduleNativeAudits(NATIVE_AUDIT_RETRY_MS)
        })
        scheduleNativeAudits()
        return DenialStorage(saved, receipt)
    }

    private fun configure(
        newMode: String,
        data: JSONObject = JSONObject(),
        scope: DriveScope? = null,
        auditChannel: AuditChannel = audit,
    ): GeckoResult<Unit> {
        uiThread()
        ownedWrite?.cancel()
        val old = pending
        val oldDocument = documentAudit
        documentAudit = null
        documentRedirect = null
        val result = GeckoResult<Unit>()
        pending = result
        mode = newMode
        driveScope = scope
        audit = auditChannel
        auditChannels[audit.route] = audit
        epoch += 1
        val revision = epoch
        configuration = data.put("type", "configure").put("mode", mode).put("epoch", revision.toString())
            .put("auditRoute", audit.route)
        val preference = workerFetch.configure(mode == "drive" && data.opt("ownedWrites") == true)
        scheduleNativeAudits()
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, CONFIGURATION_MS)
        old?.completeExceptionally(IllegalStateException("Guard configuration replaced"))
        oldDocument?.completeExceptionally(IllegalStateException("Guard document changed"))
        if (pending === result) sendConfiguration()
        preference.whenComplete { _, error ->
            if (pending !== result || epoch != revision) return@whenComplete
            if (error != null) {
                failPending("Could not configure worker channel provenance", error)
                onGuardFailure?.invoke()
            } else {
                workerFetchReady = revision
                port?.let { activateConfiguration(it, revision.toString()) }
            }
        }
        return result
    }

    override fun onConnect(candidate: WebExtension.Port) {
        if (candidate.name != NATIVE_APP || !trusted(candidate.sender) || port != null) {
            candidate.disconnect()
            return
        }
        port = candidate
        registered = false
        candidate.setDelegate(this)
    }

    override fun onPortMessage(raw: Any, candidate: WebExtension.Port) {
        if (candidate !== port || raw !is JSONObject) return
        when (raw.opt("type")) {
            "listener-registered" -> {
                if (registered) return
                val startup = JSONObject().put("type", "audit-startup").put("auditRoute", auditCheckpoint.route)
                if (!postControl(candidate, startup)) return
                registered = true
                sendConfiguration()
            }
            "prepared" -> {
                val revision = raw.string("epoch") ?: return
                if (!registered || revision != epoch.toString() || pending == null) return
                prepared = epoch
                activateConfiguration(candidate, revision)
            }
            "configured" -> {
                if (!registered || activated != epoch || raw.opt("epoch") != epoch.toString()) return
                val result = pending ?: return
                acknowledged = epoch
                handler.removeCallbacks(timeout)
                pending = null
                if (paymentOwnerTabId == null || sendPaymentOwner()) result.complete(Unit)
                else result.completeExceptionally(IllegalStateException("Could not restore payment ownership"))
            }
            "payment-request" -> {
                if (acknowledged == epoch && raw.opt("epoch") == epoch.toString() && watchesPayments) onPaymentRequest?.let { request ->
                    val tabId = raw.optInt("tabId", -2)
                    if (tabId >= -1 && reportPaymentDenial("payment-handover")) {
                        request(tabId, raw.string("origin")?.let { networkOrigin(it, WEB_SCHEMES) }, raw.opt("topLevel") == true)
                    }
                }
            }
        }
    }

    override fun onDisconnect(candidate: WebExtension.Port) {
        if (candidate !== port) return
        ownedWrite?.cancel()
        port = null
        registered = false
        acknowledged = 0L
        mode = "stopped"
        driveScope = null
        epoch += 1
        val reading = documentAudit
        documentAudit = null
        reading?.completeExceptionally(IllegalStateException("Guard disconnected"))
        failPending("Guard disconnected")
        onGuardFailure?.invoke()
    }

    override fun onMessage(nativeApp: String, raw: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
        if (nativeApp != NATIVE_APP || !trusted(sender) || raw !is JSONObject) return null
        val id = raw.string("id") ?: return null
        val revision = raw.string("epoch") ?: return null
        val route = raw.string("auditRoute") ?: return null
        if (!REQUEST_ID.matches(id) || !REQUEST_ID.matches(revision)) return null
        val current = acknowledged == epoch && revision == epoch.toString() && route == audit.route
        if (current && mode == "drive" && raw.opt("type") == "hold-owned") {
            val result = GeckoResult<Any>()
            fun finish(allowed: Boolean) = result.complete(GeckoBundle(3).apply {
                putString("id", id); putString("epoch", revision)
                putString("decision", if (allowed) Decision.ALLOW.wireName else Decision.BLOCKED.wireName)
            })
            val fence = ownedWrite
            val browserId = raw.string("browserRequestId")
            val method = raw.string("method")
            val address = raw.string("url")?.let { runCatching { URI(it) }.getOrNull() }
            val rawTab = (raw.opt("tab") as? Number)?.toDouble()
            val tab = rawTab?.toInt()
            val source = if (tab == -1) "no-tab" else "tab"
            if (browserId == null || method == null || address == null || tab == null ||
                tab < -1 || tab.toDouble() != rawTab || raw.string("action") != "form.submit" ||
                raw.string("source") != source
            ) {
                finish(false)
                return result
            }
            val observer = driveScope?.observeOwnedHold?.takeIf { method in OWNED_HOLD_METHODS }
            fun observe(stage: String) {
                if (observer != null) runCatching { observer(method, source, stage) }
            }
            observe("arrived")
            val vote = fence?.observe(OwnedWriteFence.Request(browserId, method, address, tab), id)
                ?: CompletableFuture.completedFuture(false)
            if (!vote.isDone) observe("held")
            vote.whenComplete { allowed, error ->
                val release = error == null && allowed == true
                finish(release)
                observe(if (release) "vote-allow" else "vote-deny")
            }
            return result
        }
        val phase = raw.auditPhase()
        if (phase != null) {
            if (phase == NetworkAuditPhase.PRE_RELEASE) {
                if (!current) return null
                if (raw.string("reason") == "lookup-redirect") {
                    val redirect = documentRedirect?.takeIf { mode == "read-document" } ?: return null
                    return record(raw, revision, id, phase, audit) {
                        revision == epoch.toString() && documentRedirect === redirect && redirect.release(id)
                    }
                }
                if (raw.string("reason") == "owned-write") {
                    val fence = ownedWrite?.takeIf { it.mayAudit(id) } ?: return null
                    return record(raw, revision, id, phase, audit) { fence.mayAudit(id) }?.map { reply ->
                        fence.auditCompleted(id, (reply as? GeckoBundle)?.getBoolean("audited") == true)
                        reply
                    }
                }
                if (raw.string("reason") == OWNER_PAYMENT_GATEWAY) {
                    val rawTab = (raw.opt("paymentTabId") as? Number)?.toDouble() ?: return null
                    val tab = rawTab.toInt()
                    if (tab < 0 || tab.toDouble() != rawTab || raw.string("source") != "tab") return null
                    val url = raw.string("paymentUrl") ?: return null
                    val from = raw.string("paymentFrom")
                    fun owner() = if (watchesPayments && paymentOwnerTabId == tab) onOwnerPayment?.invoke(tab, url, from) else null
                    val checkout = owner() ?: return null
                    return record(raw, revision, id, phase, audit) {
                        acknowledged == epoch && revision == epoch.toString() && route == audit.route && owner() === checkout
                    }
                }
                if (mode != "drive" && mode != "read-document") return null
            }
            // Saved denials retain their own route across a guard restart. They
            // can enter the durable journal before that route has a live sink.
            if (phase == NetworkAuditPhase.DENIAL && AUDIT_ROUTE.matches(route)) {
                return record(raw, revision, id, phase, auditChannels[route], route)
            }
            return record(raw, revision, id, phase, auditChannels[route] ?: return null)
        }
        if (!current || raw.opt("type") != "hold") return null
        val decision = try {
            when {
                mode == "drive" ->
                    driveScope?.evaluate?.invoke(raw.string("initiator"), raw.string("destination"), raw.string("action"))
                mode == "read-document" && raw.string("action") == "lookup-redirect" && raw.string("method") == "GET" ->
                    raw.string("document")?.let { documentRedirect?.evaluate(id, it) }
                else -> return null
            }
        } catch (_: RuntimeException) {
            null
        } ?: GeckoResult.fromValue(Decision.BLOCKED)
        return decision.map { value ->
            GeckoBundle(3).apply {
                putString("id", id)
                putString("epoch", revision)
                putString("decision", (value ?: Decision.BLOCKED).wireName)
            }
        }
    }

    private fun activateConfiguration(candidate: WebExtension.Port, revision: String) {
        if (candidate !== port || !registered || pending == null || activated == epoch ||
            prepared != epoch || workerFetchReady != epoch || revision != epoch.toString()
        ) return
        // Configuration replacement and the durable checkpoint run on the same main thread.
        // Only the current prepared configuration may claim ownership for a later restart.
        try {
            if (!auditCheckpoint.accept(revision, epoch, audit.route)) return
        } catch (_: RuntimeException) {
            handler.postDelayed({ activateConfiguration(candidate, revision) }, NATIVE_AUDIT_RETRY_MS)
            return
        }
        activated = epoch
        postControl(candidate, JSONObject().put("type", "activate").put("epoch", revision))
    }

    private fun sendConfiguration() {
        val current = port ?: return
        if (registered && pending != null) postControl(current, configuration)
    }

    private fun postControl(current: WebExtension.Port, message: JSONObject): Boolean =
        try {
            current.postMessage(message)
            true
        } catch (_: RuntimeException) {
            onDisconnect(current)
            current.disconnect()
            false
        }

    internal fun paymentOwnerTab(tabId: Int?) {
        uiThread()
        if (paymentOwnerTabId == tabId) return
        paymentOwnerTabId = tabId
        sendPaymentOwner()
    }

    private fun sendPaymentOwner(): Boolean {
        val current = port ?: return true
        if (acknowledged != epoch || !watchesPayments) return true
        return postControl(current, JSONObject().put("type", "payment-owner").put("epoch", auditRevision)
            .put("tabId", paymentOwnerTabId ?: -1))
    }

    private fun failPending(message: String, cause: Throwable? = null) {
        handler.removeCallbacks(timeout)
        val result = pending
        pending = null
        mode = "stopped"
        driveScope = null
        workerFetch.configure(false)
        result?.completeExceptionally(IllegalStateException(message, cause))
    }

    private fun record(
        raw: JSONObject, revision: String, id: String, phase: NetworkAuditPhase, sink: AuditChannel?,
        route: String = checkNotNull(sink).route,
        mayRelease: (() -> Boolean)? = null,
    ): GeckoResult<Any>? {
        val source = raw.string("source")?.takeIf { it == "tab" || it == "no-tab" } ?: return null
        val elapsed = (raw.opt("elapsedMs") as? Number)?.toLong()?.takeIf { it >= 0L } ?: return null
        val reason = raw.string("reason")?.takeIf { REASON.matches(it) } ?: return null
        val auditId = raw.string("auditId")?.takeIf(AUDIT_ID::matches) ?: return null
        val payment = reason == OWNER_PAYMENT_GATEWAY
        val decision = NetworkDecision(
            revision, auditId, if (payment) null else raw.string("method")?.takeIf(METHOD::matches), source,
            if (payment) null else raw.string("initiator")?.let { networkOrigin(it, AUDIT_SCHEMES) },
            if (payment) null else raw.string("destination")?.let { networkOrigin(it, AUDIT_SCHEMES) },
            phase, reason, elapsed,
        )
        val preRelease = phase == NetworkAuditPhase.PRE_RELEASE
        val result = GeckoResult<Any>()
        fun acknowledge(accepted: Boolean) {
            result.complete(GeckoBundle(4).apply {
                putString("id", id)
                putString("epoch", revision)
                putString("auditRoute", route)
                putBoolean(if (preRelease) "audited" else "stored", accepted)
            })
        }
        fun failed() {
            if (preRelease && revision == epoch.toString() && route == audit.route && mode != "stopped") retireSession()
            acknowledge(false)
        }
        try {
            val delivery = if (preRelease) checkNotNull(sink).record(decision) else persistNativeAudit(route, decision, sink).receipt
            delivery.accept({
                if (mode == "read-document" && revision == epoch.toString() && reason == "lookup-document" &&
                    route == audit.route && preRelease
                ) {
                    val reading = documentAudit
                    documentAudit = null
                    reading?.complete(Unit)
                }
                acknowledge(mayRelease?.invoke() != false)
            }, { failed() })
        } catch (_: RuntimeException) {
            failed()
        }
        return result
    }

    private fun scheduleNativeAudits(delay: Long = 0) {
        if (!nativeAuditScheduled) {
            nativeAuditScheduled = true
            handler.postDelayed(nativeAuditRetry, delay)
        }
    }

    private fun drainNativeAudits() {
        try {
            while (unsavedAudits.isNotEmpty()) {
                val (route, decision) = unsavedAudits.first()
                journal.append(route, decision)
                unsavedAudits.removeFirst()
            }
            for ((route, sink) in auditChannels) {
                if (route in nativeAuditInFlight) continue
                val item = journal.first(route) ?: continue
                nativeAuditInFlight.add(route)
                sink.stage(item).accept({
                    nativeAuditInFlight.remove(route)
                    try {
                        journal.acknowledge(route, item.requestId)
                        scheduleNativeAudits()
                    } catch (_: RuntimeException) {
                        scheduleNativeAudits(NATIVE_AUDIT_RETRY_MS)
                    }
                }, {
                    nativeAuditInFlight.remove(route)
                    scheduleNativeAudits(NATIVE_AUDIT_RETRY_MS)
                })
            }
        } catch (_: RuntimeException) {
            scheduleNativeAudits(NATIVE_AUDIT_RETRY_MS)
        }
    }

    private fun retireSession() {
        val close = onGuardFailure
        if (close != null) close() else stop().accept({}, {})
    }

    companion object {
        private const val NATIVE_APP = "lemma_guard"
        private const val EXTENSION_ID = "network-guard@lemma.invalid"
        private const val ASSET_ROOT = "resource://android/assets/lemma-guard/"
        private const val CONFIGURATION_MS = 5_000L
        private const val NATIVE_AUDIT_RETRY_MS = 250L
        private const val PAYMENT_AUDIT_ROUTE = "lemma-payment"
        private const val OWNER_PAYMENT_GATEWAY = "owner-payment-gateway"
        private val REQUEST_ID = Regex("[0-9]{1,15}")
        private val AUDIT_ID = Regex("[a-f0-9]{32}-[0-9]{1,15}-[ad]")
        private val METHOD = Regex("[A-Z]{1,16}")
        private val REASON = Regex("[a-z-]{1,32}")
        private val WEB_SCHEMES = setOf("http", "https")
        private val AUDIT_SCHEMES = WEB_SCHEMES + setOf("ws", "wss")
        private val OWNED_HOLD_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")
        private val owners = WeakHashMap<GeckoRuntime, GeckoResult<NetworkGuard>>()
        private val readyOwners = WeakHashMap<GeckoRuntime, NetworkGuard>()

        internal fun ownedWrites(
            runtime: GeckoRuntime, page: URI, mayOwnWorker: Boolean, expected: RequestEndpoint? = null,
            requiresPasskey: Boolean = false,
        ): OwnedWriteFence? {
            uiThread()
            return readyOwners[runtime]?.reserveOwnedWrite(page, mayOwnWorker, expected, requiresPasskey)
        }

        internal fun fullOwner(context: Context, runtime: GeckoRuntime, audit: AuditChannel): GeckoResult<NetworkGuard> {
            uiThread()
            val existing = owners[runtime]
            return (existing ?: install(context, runtime, audit, "lemma-drive-delivery.sqlite")).map { installed ->
                checkNotNull(installed).also {
                    check(!it.paymentOnly && it.mode == "stopped" && it.onGuardFailure == null) {
                        "Drive needs an idle dedicated guarded runtime"
                    }
                }
            }
        }
        // Also recognized by the WebExtension's standalone lookup guard.
        private val PAYMENT_GATEWAYS = setOf(
            "razorpay.com", "payu.in", "payu.com", "cashfree.com", "juspay.in", "juspay.com",
            "billdesk.com", "ccavenue.com", "paytm.com", "phonepe.com", "stripe.com", "paypal.com",
        )

        /**
         * Add payment detection to a Drive-owned runtime. The seat's ordinary DriveGuard
         * continues to govern other traffic. Reuse a full NetworkGuard when the host has one.
         */
        internal fun paymentMonitor(context: Context, runtime: GeckoRuntime): GeckoResult<NetworkGuard> {
            uiThread()
            val existing = owners[runtime]
            val installed = existing ?: run {
                val payments = NativeAuditJournal(context, "lemma-payment-audit.sqlite")
                val destination = AuditDestination(PAYMENT_AUDIT_ROUTE, NetworkAudit { decision ->
                    payments.append(PAYMENT_AUDIT_ROUTE, decision.copy(method = null, initiator = null, destination = null))
                })
                val channel = AuditChannel(destination.endpoint(context))
                install(context, runtime, channel, "lemma-payment-delivery.sqlite", paymentOnly = true)
            }
            return installed.then { network ->
                val guard = checkNotNull(network)
                if (guard.paymentOnly) {
                    guard.watchPaymentGateways(PAYMENT_GATEWAYS).map { guard }
                }
                else GeckoResult.fromValue(guard)
            }
        }

        /** Install the blocking listener before opening any guarded tab. One owner per runtime. */
        internal fun install(
            context: Context, runtime: GeckoRuntime, audit: AuditChannel, journalName: String,
            paymentOnly: Boolean = false,
        ): GeckoResult<NetworkGuard> {
            uiThread()
            check(runtime !in owners) { "This Gecko runtime already has a guard owner" }
            val controller = runtime.webExtensionController
            val result = GeckoResult<NetworkGuard>()
            val main = Handler(Looper.getMainLooper())
            val fail = GeckoResult.Consumer<Throwable> { error ->
                main.post {
                    owners.remove(runtime)
                    readyOwners.remove(runtime)
                    result.completeExceptionally(error ?: IllegalStateException("Guard installation failed"))
                }
            }
            controller.ensureBuiltIn(ASSET_ROOT, EXTENSION_ID).then { initial ->
                val extension = checkNotNull(initial)
                // Setting this permission reloads the background page and disconnects its startup port.
                if (extension.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(extension)
                else controller.setAllowedInPrivateBrowsing(extension, true)
            }.accept({ installed ->
                main.post {
                    try {
                        val extension = checkNotNull(installed)
                        val guard = NetworkGuard(extension, audit, NativeAuditJournal(context, journalName))
                        guard.paymentOnly = paymentOnly
                        val stopped = guard.configure(if (paymentOnly) "payment-idle" else "stopped")
                        extension.setMessageDelegate(guard, NATIVE_APP)
                        stopped.accept({
                            guard.scheduleNativeAudits()
                            readyOwners[runtime] = guard
                            result.complete(guard)
                        }, { error ->
                            main.post {
                                extension.setMessageDelegate(null, NATIVE_APP)
                                guard.port?.disconnect()
                                fail.accept(error)
                            }
                        })
                    } catch (error: RuntimeException) {
                        fail.accept(error)
                    }
                }
            }, fail)
            owners[runtime] = result
            return result
        }

        private fun trusted(sender: WebExtension.MessageSender): Boolean =
            sender.webExtension.id == EXTENSION_ID &&
                sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION && sender.session == null

        private fun uiThread() {
            check(Looper.myLooper() == Looper.getMainLooper()) { "Network guard requires the Android main thread" }
        }
    }

    internal fun gatewayHosts(): Set<String> {
        val extra = configuration.optJSONArray("gatewayHosts")
        return PAYMENT_GATEWAYS + (extra?.let { hosts -> List(hosts.length()) { hosts.getString(it) } } ?: emptyList())
    }

    internal fun isPaymentGateway(raw: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        if (uri.scheme !in WEB_SCHEMES) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return false
        return gatewayHosts().any { host == it || host.endsWith(".$it") }
    }

    internal fun observePayments(
        onRequest: (Int, String?, Boolean) -> Unit, owner: (Int, String, String?) -> Any?, onFailure: () -> Unit,
    ): AutoCloseable {
        uiThread()
        check(onPaymentRequest == null)
        if (paymentOnly) watchSession(onFailure)
        onPaymentRequest = onRequest
        onOwnerPayment = owner
        return AutoCloseable {
            uiThread()
            if (onPaymentRequest === onRequest) {
                onPaymentRequest = null
                onOwnerPayment = null
                paymentOwnerTab(null)
                if (paymentOnly) {
                    onGuardFailure = null
                    configure("payment-idle", auditChannel = initialAudit).accept({}, {})
                }
            }
        }
    }
}

@Suppress("UnsafeOptInUsageError")
private fun geckoWorkerFetchPreference(): WorkerFetchPreference {
    // Gecko 145's parent Fetch IPC drops the service-worker bypass flag. The
    // older worker fetch path carries it on the HTTP channel for the proof.
    val name = "dom.workers.pFetch.enabled"
    return WorkerFetchPreference(
        read = {
            GeckoPreferenceController.getGeckoPref(name).asFuture().thenApply { pref ->
                WorkerFetchPreference.Value(checkNotNull(pref?.defaultValue as? Boolean), pref?.userValue as? Boolean)
            }
        },
        writeDefault = { value ->
            GeckoPreferenceController.setGeckoPref(name, value, GeckoPreferenceController.PREF_BRANCH_DEFAULT)
                .asFuture().thenApply { Unit }
        },
    )
}

private fun <T> GeckoResult<T>.asFuture(): CompletableFuture<T?> = CompletableFuture<T?>().also { result ->
    accept({ result.complete(it) }, { result.completeExceptionally(it ?: IllegalStateException("Gecko preference failed")) })
}

private fun JSONObject.string(key: String): String? = opt(key) as? String

internal fun JSONObject.auditPhase(): NetworkAuditPhase? = when (opt("type")) {
    "audit-before-release" -> NetworkAuditPhase.PRE_RELEASE.takeIf { opt("allow") == true }
    "audit-denial" -> NetworkAuditPhase.DENIAL.takeIf { opt("allow") == false }
    else -> null
}

internal fun DrivePolicy.configuration() = JSONObject()
    .put("site", site)
    .put("safe", JSONArray(safe.map(RequestRoute::configuration)))
    .put("guarded", JSONArray(guarded.map { it.request.configuration().put("action", it.action.wireName) }))
    .put("gatewayHosts", JSONArray(gateways.toList()))

private fun RequestRoute.configuration() = JSONObject().put("method", method).put("url", url)
