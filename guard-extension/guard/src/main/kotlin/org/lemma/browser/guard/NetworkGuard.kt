// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.os.Handler
import android.os.Looper
import java.util.WeakHashMap
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.rules.Decision
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

data class NetworkDecision(
    val epoch: String,
    val requestId: String,
    val method: String?,
    val source: String,
    val initiator: String?,
    val destination: String?,
    val allowed: Boolean,
    val reason: String,
    val elapsedMs: Long,
)

fun interface NetworkAudit {
    fun record(decision: NetworkDecision)
}

/**
 * Guard for a runtime owned by the AI/browser host. The runtime must have no unguarded
 * sessions when guard installation begins. Use this API on the Android main thread.
 */
class NetworkGuard private constructor(
    internal val extension: WebExtension,
    private val audit: NetworkAudit,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    private val handler = Handler(Looper.getMainLooper())
    private var port: WebExtension.Port? = null
    private var registered = false
    private var epoch = 0L
    private var acknowledged = 0L
    private var mode = "stopped"
    private var drivePolicy: DrivePolicy? = null
    private var configuration = JSONObject()
    private var pending: GeckoResult<Unit>? = null
    private var documentAudit: GeckoResult<Unit>? = null
    private val documentSinks = linkedMapOf<String, NetworkAudit>()
    private val nativeAudits = ArrayDeque<NetworkDecision>()
    private var nativeAuditSequence = 0L
    private var missedNativeAudits = 0L
    private var nativeAuditScheduled = false
    private val nativeAuditRetry = Runnable { drainNativeAudits() }
    private val timeout = Runnable { failPending("Guard configuration timed out") }

    /** Wait for acknowledgment before granting AI control or issuing a step. */
    internal fun drive(policy: DrivePolicy): GeckoResult<Unit> = configure("drive", policy.configuration(), policy)

    /** Cancels outstanding holds and parks the network listener. */
    fun stop(): GeckoResult<Unit> = configure("stopped")

    internal fun document(uri: String, audited: GeckoResult<Unit>, sink: NetworkAudit): GeckoResult<Unit> =
        configure("read-document", JSONObject().put("document", uri)).also {
            documentAudit = audited
            documentSinks[epoch.toString()] = sink
            if (documentSinks.size > 16) documentSinks.remove(documentSinks.keys.first())
        }

    /** Compose with the host navigation delegate before dispatching external URLs. */
    fun navigationDecision(uri: String): GeckoResult<AllowOrDeny>? {
        uiThread()
        if (networkOrigin(uri.substringBefore('#'), WEB_SCHEMES) != null) return null
        reportNavigationDenial("external-navigation")
        return GeckoResult.deny()
    }

    internal fun reportNavigationDenial(reason: String) {
        uiThread()
        enqueueNativeAudit(NetworkDecision(
            epoch.toString(), "navigation-${++nativeAuditSequence}", null, "navigation", null, null,
            false, reason, 0,
        ))
    }

    private fun configure(
        newMode: String,
        data: JSONObject = JSONObject(),
        policy: DrivePolicy? = null,
    ): GeckoResult<Unit> {
        uiThread()
        val old = pending
        val oldDocument = documentAudit
        documentAudit = null
        val result = GeckoResult<Unit>()
        pending = result
        mode = newMode
        drivePolicy = policy
        epoch += 1
        configuration = data.put("type", "configure").put("mode", mode).put("epoch", epoch.toString())
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, CONFIGURATION_MS)
        old?.completeExceptionally(IllegalStateException("Guard configuration replaced"))
        oldDocument?.completeExceptionally(IllegalStateException("Guard document changed"))
        sendConfiguration()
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
                registered = true
                sendConfiguration()
            }
            "configured" -> {
                if (!registered || raw.opt("epoch") != epoch.toString()) return
                acknowledged = epoch
                handler.removeCallbacks(timeout)
                val result = pending
                pending = null
                result?.complete(Unit)
            }
            "audit-overflow" -> {
                val count = (raw.opt("count") as? Number)?.toLong()?.takeIf { it > 0L } ?: return
                enqueueNativeAudit(NetworkDecision(
                    epoch.toString(), "overflow-$count", null, "extension", null, null, false, "audit-overflow", 0,
                ))
            }
        }
    }

    override fun onDisconnect(candidate: WebExtension.Port) {
        if (candidate !== port) return
        port = null
        registered = false
        acknowledged = 0L
        mode = "stopped"
        drivePolicy = null
        epoch += 1
        configuration = JSONObject().put("type", "configure").put("mode", mode).put("epoch", epoch.toString())
        val reading = documentAudit
        documentAudit = null
        reading?.completeExceptionally(IllegalStateException("Guard disconnected"))
        failPending("Guard disconnected")
    }

    override fun onMessage(nativeApp: String, raw: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
        if (nativeApp != NATIVE_APP || !trusted(sender) || raw !is JSONObject) return null
        val id = raw.string("id") ?: return null
        val revision = raw.string("epoch") ?: return null
        if (!REQUEST_ID.matches(id) || !REQUEST_ID.matches(revision)) return null
        val current = acknowledged == epoch && revision == epoch.toString()
        val denial = raw.opt("type") == "audit-denial" && raw.opt("allow") == false
        val release = raw.opt("type") == "audit-before-release" && raw.opt("allow") == true && current &&
            (mode == "drive" || mode == "read-document")
        if (denial || release) {
            val recorded = try {
                record(raw)
            } catch (_: RuntimeException) {
                if (current) stop().accept({}, {})
                false
            }
            return GeckoResult.fromValue(JSONObject().put("id", id).put("epoch", revision).put("audited", recorded))
        }
        if (!current || mode != "drive" || raw.opt("type") != "hold") return null
        val decision = try {
            drivePolicy?.evaluate(raw.string("initiator"), raw.string("destination"), raw.string("action"))
        } catch (_: RuntimeException) {
            Decision.BLOCKED
        } ?: Decision.BLOCKED
        return GeckoResult.fromValue(JSONObject().put("id", id).put("epoch", revision).put("decision", decision.wireName))
    }

    private fun sendConfiguration() {
        val current = port ?: return
        if (!registered) return
        try {
            current.postMessage(configuration)
        } catch (_: RuntimeException) {
            onDisconnect(current)
            current.disconnect()
        }
    }

    private fun failPending(message: String) {
        handler.removeCallbacks(timeout)
        val result = pending
        pending = null
        result?.completeExceptionally(IllegalStateException(message))
    }

    private fun record(raw: JSONObject): Boolean {
        val revision = raw.string("epoch")?.takeIf(REQUEST_ID::matches) ?: return false
        val id = raw.string("id")?.takeIf(REQUEST_ID::matches) ?: return false
        val source = raw.string("source")?.takeIf { it == "tab" || it == "no-tab" } ?: return false
        val allowed = raw.opt("allow") as? Boolean ?: return false
        val elapsed = (raw.opt("elapsedMs") as? Number)?.toLong()?.takeIf { it >= 0L } ?: return false
        val reason = raw.string("reason")?.takeIf { REASON.matches(it) } ?: return false
        val sink = documentSinks[revision] ?: audit
        sink.record(NetworkDecision(
            revision, id, raw.string("method")?.takeIf(METHOD::matches), source,
            raw.string("initiator")?.let { networkOrigin(it, AUDIT_SCHEMES) },
            raw.string("destination")?.let { networkOrigin(it, AUDIT_SCHEMES) },
            allowed, reason, elapsed,
        ))
        if (mode == "read-document" && revision == epoch.toString() && reason == "lookup-document" && allowed) {
            val reading = documentAudit
            documentAudit = null
            reading?.complete(Unit)
        }
        return true
    }

    private fun enqueueNativeAudit(decision: NetworkDecision) {
        if (nativeAudits.size < NATIVE_AUDIT_CAPACITY) nativeAudits.addLast(decision)
        else missedNativeAudits += 1
        if (!nativeAuditScheduled) {
            nativeAuditScheduled = true
            handler.post(nativeAuditRetry)
        }
    }

    private fun drainNativeAudits() {
        try {
            while (nativeAudits.isNotEmpty()) {
                audit.record(nativeAudits.first())
                nativeAudits.removeFirst()
            }
            if (missedNativeAudits > 0L) {
                audit.record(NetworkDecision(
                    epoch.toString(), "native-overflow-$missedNativeAudits", null, "navigation", null, null,
                    false, "audit-overflow", 0,
                ))
                missedNativeAudits = 0
            }
            nativeAuditScheduled = false
        } catch (_: RuntimeException) {
            if (mode != "stopped") stop().accept({}, {})
            handler.postDelayed(nativeAuditRetry, NATIVE_AUDIT_RETRY_MS)
        }
    }

    companion object {
        private const val NATIVE_APP = "lemma_guard"
        private const val EXTENSION_ID = "network-guard@lemma.invalid"
        private const val ASSET_ROOT = "resource://android/assets/lemma-guard/"
        private const val CONFIGURATION_MS = 5_000L
        private const val NATIVE_AUDIT_CAPACITY = 256
        private const val NATIVE_AUDIT_RETRY_MS = 250L
        private val REQUEST_ID = Regex("[0-9]{1,15}")
        private val METHOD = Regex("[A-Z]{1,16}")
        private val REASON = Regex("[a-z-]{1,32}")
        private val WEB_SCHEMES = setOf("http", "https")
        private val AUDIT_SCHEMES = WEB_SCHEMES + setOf("ws", "wss")
        private val owners = WeakHashMap<GeckoRuntime, GeckoResult<NetworkGuard>>()

        /** Install the blocking listener before opening any guarded tab. One owner per runtime. */
        fun install(runtime: GeckoRuntime, audit: NetworkAudit): GeckoResult<NetworkGuard> {
            uiThread()
            check(runtime !in owners) { "This Gecko runtime already has a guard owner" }
            val controller = runtime.webExtensionController
            val result = GeckoResult<NetworkGuard>()
            val main = Handler(Looper.getMainLooper())
            val fail = GeckoResult.Consumer<Throwable> { error ->
                main.post {
                    owners.remove(runtime)
                    result.completeExceptionally(error ?: IllegalStateException("Guard installation failed"))
                }
            }
            controller.ensureBuiltIn(ASSET_ROOT, EXTENSION_ID).then { initial ->
                controller.setAllowedInPrivateBrowsing(checkNotNull(initial), true)
            }.accept({ installed ->
                main.post {
                    try {
                        val extension = checkNotNull(installed)
                        val guard = NetworkGuard(extension, audit)
                        val stopped = guard.stop()
                        extension.setMessageDelegate(guard, NATIVE_APP)
                        stopped.accept({ result.complete(guard) }, { error ->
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
}

private fun JSONObject.string(key: String): String? = opt(key) as? String

private fun DrivePolicy.configuration() = JSONObject()
    .put("site", site)
    .put("safe", JSONArray(safe.map(RequestRoute::configuration)))
    .put("guarded", JSONArray(guarded.map { it.request.configuration().put("action", it.action.wireName) }))
    .put("gatewayHosts", JSONArray(gateways.toList()))

private fun RequestRoute.configuration() = JSONObject().put("method", method).put("url", url)
