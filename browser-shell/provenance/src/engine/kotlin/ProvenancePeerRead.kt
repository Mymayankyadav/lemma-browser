// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.UUID
import org.json.JSONObject
import org.lemma.browser.guard.AuditChannel
import org.lemma.browser.guard.GuardChannel
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.lookups.MAX_RECIPE_RESULT_CHARS
import org.lemma.browser.lookups.ProvenanceAddresses
import org.lemma.browser.lookups.acceptsProvenanceResponse
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension

/** Verify headers on the actual guarded request. An image probe consumes no body or local pixels. */
internal class ProvenancePeerRead(
    private val runtime: GeckoRuntime,
    private val guard: NetworkGuard,
    private val audit: AuditChannel,
    input: Bundle,
    private val image: Boolean,
    private val finish: (JSONObject?) -> Unit,
) : WebExtension.MessageDelegate {
    private val address = checkNotNull(input.getString("address")).also {
        val valid = if (image) ProvenanceAddresses.image(it) else ProvenanceAddresses.publisher(it)
        require(valid?.toASCIIString() == it)
    }
    private val pin = checkNotNull(input.getByteArray("peer"))
    private val rule = checkNotNull(input.getBinder("readRule"))
    private val config = JSONObject(checkNotNull(input.getString("extraction")).also { require(it.length <= 4096) })
        .put("type", "read")
    private var open = true
    private var tab: GeckoSession? = null
    private var observer: WebExtension? = null
    private var audited = false
    private val attempt = UUID.randomUUID().toString()
    private var requestId: String? = null
    private var peerAccepted = false
    private var evidence: JSONObject? = null

    fun start() {
        val main = Handler(Looper.getMainLooper())
        val controller = runtime.webExtensionController
        controller.ensureBuiltIn("resource://android/assets/lemma-provenance-peer/", PEER_ID).then { initial ->
            val extension = checkNotNull(initial)
            if (extension.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(extension)
            else controller.setAllowedInPrivateBrowsing(extension, true)
        }.accept({ extension ->
            main.post {
                if (open && extension != null) {
                    observer = extension
                    extension.setMessageDelegate(this, PEER_APP)
                    GuardChannel.call(rule, GuardChannel.EVALUATE, Bundle.EMPTY).accept({ vote ->
                        if (open && vote?.getBoolean("allowed") == true) configure() else failed()
                    }, { failed() })
                }
            }
        }, { main.post { failed() } })
    }

    private fun configure() {
        val acknowledged = GeckoResult<Unit>()
        acknowledged.accept({ audited = true; deliver() }, { failed() })
        guard.document(address, acknowledged, audit, redirect = null).accept({
            if (open) runCatching { load() }.onFailure { failed() }
        }, { failed() })
    }

    private fun load() {
        guard.watchSession(::failed)
        val session = GeckoSession(GeckoSessionSettings.Builder().contextId("ai:public")
            .usePrivateMode(true).useTrackingProtection(true).build())
        tab = session
        if (!image) session.webExtensionController.setMessageDelegate(guard.extension, this, READER_APP)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny> =
                if (open && request.isDirectNavigation && !request.isRedirect && request.uri == address) GeckoResult.allow()
                else guard.denyNavigation(audit, "lookup-navigation")

            override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny> = guard.denyNavigation(audit, "lookup-subframe")
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                // BF3 intentionally cancels non-HTML bodies. The observer receives the image headers.
                if (!success && !image) failed()
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = failed()
            override fun onKill(session: GeckoSession) = failed()
        }
        session.open(runtime)
        session.setActive(true)
        session.load(GeckoSession.Loader().uri(address).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE))
    }

    override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
        if (!open || message !is JSONObject) return null
        if (nativeApp == PEER_APP && sender.webExtension.id == PEER_ID && sender.session == null &&
            sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION) {
            val id = message.optString("requestId")
            if (message.optString("phase") == "begin") {
                val belongs = requestId == null && tab != null && id.length in 1..64 &&
                    message.optString("url") == address && message.optString("method") == "GET" &&
                    message.optBoolean("incognito") && message.optInt("tab", -1) >= 0
                if (belongs) requestId = id
                return GeckoResult.fromValue(GeckoBundle(1).apply { if (belongs) putString("attempt", attempt) })
            }
            if (message.optString("phase") != "headers" || message.optString("attempt") != attempt || id != requestId)
                return null
            peerAccepted = message.optString("method") == "GET" && acceptsProvenanceResponse(address, pin,
                message.optString("url"), message.optString("ip"), message.optInt("status"), message.optString("mime"),
                message.optBoolean("cached", true), image)
            val allowBody = peerAccepted && !image
            if (!peerAccepted) failed() else deliver()
            return GeckoResult.fromValue(GeckoBundle(1).apply { putBoolean("acceptDocument", allowBody) })
        }
        if (image || nativeApp != READER_APP || sender.webExtension.id != guard.extension.id ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
            !sender.isTopLevel || sender.session !== tab || sender.url != address) return null
        return when (message.optString("type")) {
            "ready" -> GeckoResult.fromValue(GeckoBundle.fromJSONObject(config))
            "result" -> {
                if (message.toString().length > MAX_RECIPE_RESULT_CHARS) failed()
                else { evidence = message; deliver() }
                null
            }
            "failed" -> { failed(); null }
            else -> null
        }
    }

    private fun deliver() {
        if (!open || !audited || !peerAccepted) return
        if (image) finish(JSONObject().put("reachable", true)) else evidence?.let(finish)
    }

    private fun failed() { if (open) finish(null) }

    fun close() {
        open = false
        observer?.setMessageDelegate(null, PEER_APP)
        tab?.takeIf { it.isOpen }?.close()
        tab = null
    }

    private companion object {
        const val PEER_ID = "provenance-peer@lemma.invalid"
        const val PEER_APP = "lemma_provenance_peer"
        const val READER_APP = "lemma_reader"
    }
}
