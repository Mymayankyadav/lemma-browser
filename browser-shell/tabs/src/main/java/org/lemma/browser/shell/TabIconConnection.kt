// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** Only this owned top-level document can supply a bounded favicon reply. No page/body text is read. */
internal class TabIconConnection(
    private val session: GeckoSession,
    private val extension: WebExtension,
    private val cache: TabFaviconCache,
    private val allowed: () -> Boolean,
    private val canRead: (String) -> Boolean,
    private val ready: (Bitmap) -> Unit,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    private var port: WebExtension.Port? = null
    private var closed = false
    private val request = TabIconEpoch()

    init { session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP) }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (closed || sender.webExtension.id != extension.id || !sender.isTopLevel || sender.session !== session ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
            webAddress(sender.url) == null) {
            closePort(port)
            return
        }
        suspend()
        this.port?.let(::closePort)
        this.port = port
        port.setDelegate(this)
        read()
    }

    fun read() {
        val active = port ?: return
        if (closed || !allowed()) return
        val epoch = request.next()
        runCatching { active.postMessage(JSONObject().put("type", "read").put("epoch", epoch)) }
    }

    fun suspend() {
        request.cancel()
        port?.let { runCatching { it.postMessage(JSONObject().put("type", "cancel")) } }
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (closed || this.port !== port || message !is String || message.length > 90_000) return
        val payload = runCatching { JSONObject(message) }.getOrNull() ?: return
        if (payload.optString("type") != "icon" || !request.accepts(payload.optInt("epoch", -1))) return
        val document = payload.optString("document")
        val source = webAddress(port.sender.url) ?: return
        val target = webAddress(document) ?: return
        if (source.scheme != target.scheme || source.host != target.host || source.port != target.port ||
            !allowed() || !canRead(document)) return
        val data = runCatching { Base64.decode(payload.optString("data"), Base64.DEFAULT) }.getOrNull() ?: return
        val icon = cache.decode(data) ?: return
        cache.put(document, icon)
        ready(icon)
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (this.port === port) {
            this.port = null
            request.cancel()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        suspend()
        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
        port?.let(::closePort)
        port = null
    }

    private fun closePort(port: WebExtension.Port) {
        // Ask the peer to close; Gecko 145 may already have a native disconnect queued.
        runCatching { port.postMessage(JSONObject().put("type", "close-port")) }
    }

    private companion object { const val NATIVE_APP = "lemma.tab_icons" }
}
