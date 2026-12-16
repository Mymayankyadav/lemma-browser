// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** Only this owned top-level document can supply a bounded favicon reply. No page/body text is read. */
internal class TabIconConnection private constructor(
    private val session: GeckoSession,
    private val extension: WebExtension,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    private var port: WebExtension.Port? = null

    /** B44 (#86): the owning page waits on this before it closes the session. */
    var drain: PortDrain<WebExtension.Port>? = null
    private val request = TabIconEpoch()
    private val readers = mutableSetOf<Reader>()

    inner class Reader internal constructor(
        val cache: TabFaviconCache,
        val allowed: () -> Boolean,
        val canRead: (String) -> Boolean,
        val ready: (Bitmap) -> Unit,
    ) : AutoCloseable {
        var preferredIcon: Pair<String, String>? = null
            private set

        fun read(preferred: String? = null, document: String? = null) {
            if (this !in readers || !allowed()) return
            preferredIcon = if (preferred != null && document != null) preferred to document else null
            this@TabIconConnection.read()
        }

        fun suspend() {
            preferredIcon = null
            if (readers.none { it !== this && it.allowed() }) cancelRequest()
        }

        override fun close() {
            if (readers.remove(this)) suspend()
        }
    }

    init { session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP) }

    fun observe(
        cache: TabFaviconCache,
        allowed: () -> Boolean,
        canRead: (String) -> Boolean,
        ready: (Bitmap) -> Unit,
    ): Reader = Reader(cache, allowed, canRead, ready).also {
        readers += it
        it.read()
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (sender.webExtension.id != extension.id || !sender.isTopLevel || sender.session !== session ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
            webAddress(sender.url) == null) {
            closePort(port)
            return
        }
        cancelRequest()
        this.port?.let(::closePort)
        this.port = port
        drain?.track(port)
        port.setDelegate(this)
        read()
    }

    private fun read() {
        val active = port ?: return
        val watching = readers.filter { it.allowed() }
        if (watching.isEmpty()) return
        val preferred = watching.firstNotNullOfOrNull { it.preferredIcon }
        val epoch = request.next()
        runCatching {
            active.postMessage(JSONObject().put("type", "read").put("epoch", epoch)
                .put("preferred", preferred?.first).put("document", preferred?.second))
        }
    }

    private fun cancelRequest() {
        request.cancel()
        port?.let { runCatching { it.postMessage(JSONObject().put("type", "cancel")) } }
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (this.port !== port || message !is String || message.length > 90_000) return
        val payload = runCatching { JSONObject(message) }.getOrNull() ?: return
        if (payload.optString("type") != "icon" || !request.accepts(payload.optInt("epoch", -1))) return
        val document = payload.optString("document")
        val source = webAddress(port.sender.url) ?: return
        val target = webAddress(document) ?: return
        if (source.scheme != target.scheme || source.host != target.host || source.port != target.port) return
        val recipients = readers.filter { it.allowed() && it.canRead(document) }
        if (recipients.isEmpty()) return
        val data = runCatching { Base64.decode(payload.optString("data"), Base64.DEFAULT) }.getOrNull() ?: return
        val icon = recipients.first().cache.decode(data) ?: return
        for (reader in recipients) {
            if (reader !in readers || !reader.allowed() || !reader.canRead(document)) continue
            reader.cache.put(document.substringBefore('#'), icon)
            reader.ready(icon)
        }
    }

    override fun onDisconnect(port: WebExtension.Port) {
        drain?.disconnecting(port)
        if (this.port === port) {
            this.port = null
            request.cancel()
        }
    }

    /** The page is closing: ask the peer to disconnect while the session is still open. */
    fun retire() {
        cancelRequest()
        port?.let(::closePort)
        readers.clear()
        // Gecko keeps a closed session reachable from native code. Leave nothing of this page registered on it.
        val controller = session.webExtensionController
        if (controller.getMessageDelegate(extension, NATIVE_APP) === this) controller.setMessageDelegate(extension, null, NATIVE_APP)
    }

    private fun closePort(port: WebExtension.Port) {
        // Ask the peer to close; Gecko 145 may already have a native disconnect queued.
        runCatching { port.postMessage(JSONObject().put("type", "close-port")) }
    }

    companion object {
        private const val NATIVE_APP = "lemma.tab_icons"

        fun bind(session: GeckoSession, extension: WebExtension): TabIconConnection =
            session.webExtensionController.getMessageDelegate(extension, NATIVE_APP) as? TabIconConnection
                ?: TabIconConnection(session, extension)
    }
}
