// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.json.JSONObject
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoTabSessionKind
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** Video state comes from the packaged observer in the owned Personal document. */
internal class TabInlineVideo private constructor(
    private val session: GeckoSession,
    private val extension: WebExtension,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    private var currentPort: WebExtension.Port? = null
    private var state = State.NONE
    private var closed = false

    val playing get() = state == State.PLAYING
    val canControl get() = state != State.NONE

    init { session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP) }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (closed || sender.session !== session || sender.webExtension.id != extension.id ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
            !sender.isTopLevel || webAddress(sender.url) == null
        ) {
            send(port, "detach")
            return
        }
        resetDocument()
        currentPort = port
        port.setDelegate(this)
        send(port, "observe")
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (currentPort !== port) return
        state = when (message) {
            "playing" -> State.PLAYING
            "paused" -> State.PAUSED
            "none" -> State.NONE
            else -> return
        }
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (currentPort !== port) return
        currentPort = null
        state = State.NONE
    }

    fun togglePlayback() {
        if (!canControl) return
        currentPort?.let { send(it, if (playing) "pause" else "play") }
    }

    fun resetDocument() {
        val previous = currentPort
        currentPort = null
        state = State.NONE
        previous?.let { send(it, "detach") }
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

        fun bind(session: GeckoSession, extension: WebExtension): TabInlineVideo? {
            if (geckoTabSessionKind(session) != TabSessionKind.PERSONAL) return null
            return session.webExtensionController.getMessageDelegate(extension, NATIVE_APP) as? TabInlineVideo
                ?: TabInlineVideo(session, extension)
        }
    }
}
