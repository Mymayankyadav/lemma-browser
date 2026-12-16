// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.json.JSONObject
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoTabSessionKind
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** Video state comes from the packaged observer in the owned Personal tab's documents. */
internal class TabInlineVideo private constructor(
    private val session: GeckoSession,
    private val extension: WebExtension,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    private val frames = mutableMapOf<WebExtension.Port, State>()

    /** B44 (#86): the owning page waits on this before it closes the session. */
    var drain: PortDrain<WebExtension.Port>? = null
    private var closed = false

    val playing get() = frames.containsValue(State.PLAYING)
    val canControl get() = frames.values.any { it != State.NONE }

    init { session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP) }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (closed || sender.session !== session || sender.webExtension.id != extension.id ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
            webAddress(sender.url) == null || (!sender.isTopLevel && frames.size >= MAX_FRAME_PORTS)
        ) {
            send(port, "detach")
            return
        }
        frames[port] = State.NONE
        drain?.track(port)
        port.setDelegate(this)
        send(port, "observe")
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (port !in frames) return
        frames[port] = when (message) {
            "playing" -> State.PLAYING
            "paused" -> State.PAUSED
            "none" -> State.NONE
            else -> return
        }
    }

    override fun onDisconnect(port: WebExtension.Port) {
        drain?.disconnecting(port)
        frames.remove(port)
    }

    fun setPlaying(value: Boolean) {
        val target = if (value) State.PAUSED else State.PLAYING
        val port = frames.entries.firstOrNull { it.value == target }?.key ?: return
        send(port, if (value) "play" else "pause")
    }

    fun resetDocument() {
        val previous = frames.keys.toList()
        frames.clear()
        previous.forEach { send(it, "detach") }
    }

    override fun close() {
        if (closed) return
        closed = true
        resetDocument()
        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
    }

    private fun send(port: WebExtension.Port, type: String) {
        runCatching { port.postMessage(JSONObject().put("type", type)) }
    }

    private enum class State { NONE, PLAYING, PAUSED }

    companion object {
        private const val NATIVE_APP = "lemma.tab_media"
        private const val MAX_FRAME_PORTS = 64

        fun bind(session: GeckoSession, extension: WebExtension): TabInlineVideo? {
            if (geckoTabSessionKind(session) != TabSessionKind.PERSONAL) return null
            return session.webExtensionController.getMessageDelegate(extension, NATIVE_APP) as? TabInlineVideo
                ?: TabInlineVideo(session, extension)
        }
    }
}
