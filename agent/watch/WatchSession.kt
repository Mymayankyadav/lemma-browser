// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.lemma.browser.agent.decodeGeckoPortMessage
import org.lemma.browser.agent.requestPeerClose
import org.lemma.browser.rules.Origin
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture

data class WatchAuditEvent(val operation: WatchOperation?, val count: Int, val applied: Boolean)

fun interface WatchAudit {
    fun record(event: WatchAuditEvent)
}

/** Attach to the tab the owner chose for Watch. UI thread only. */
class WatchSession internal constructor(
    private val session: GeckoSession,
    private val extension: WebExtension,
    private val isWatching: () -> Boolean,
    private val audit: WatchAudit,
    private val policy: WatchPolicy,
    private val originOf: (URI) -> Origin?,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    constructor(session: GeckoSession, extension: WebExtension, isWatching: () -> Boolean, audit: WatchAudit, policy: WatchPolicy) :
        this(session, extension, isWatching, audit, policy, ::watchOrigin)

    private class Pending(val id: Long, val audit: WatchAuditEvent, val reply: CompletableFuture<Any>, val timeout: Runnable)
    private val handler = Handler(Looper.getMainLooper())
    private var port: WebExtension.Port? = null
    private var documentOrigin: Origin? = null
    private var pending: Pending? = null
    private var sequence = 0L
    private var started = false
    private var closed = false

    init {
        checkMainThread()
        require(extension.id == EXTENSION_ID)
        require(!session.settings.usePrivateMode) { "Private tabs cannot attach to Watch" }
        session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP)
    }

    /** Called from the owner's Watch Start or Resume control. Filters also apply without a chat. */
    fun resumeFromOwner(): Boolean {
        checkMainThread()
        if (closed || !isWatching() || session.settings.usePrivateMode ||
            port != null && !permitted(WatchAction.READ)) return false
        started = true
        val current = port ?: return true
        val sent = send(current, JSONObject().put("type", "start"))
        if (!sent) started = false
        return sent
    }

    fun pause() {
        checkMainThread()
        pauseControls()
        port?.let { send(it, JSONObject().put("type", "pause")) }
    }

    /** Returns B12 item refs and redacted names. Values are untrusted page content. */
    fun read(): CompletableFuture<JSONObject> = request("read", null).thenApply { it as JSONObject }

    fun apply(command: WatchCommand): CompletableFuture<Boolean> = request("apply", command).thenApply { it == true }

    fun apply(raw: JSONObject): CompletableFuture<Boolean> = apply(WatchCommand.parse(raw))

    override fun onConnect(candidate: WebExtension.Port) {
        val sender = candidate.sender
        val uri = runCatching { URI(sender.url) }.getOrNull()
        val origin = uri?.let(originOf)
        if (closed || sender.session !== session || sender.webExtension.id != EXTENSION_ID || !sender.isTopLevel ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT || uri?.host == null ||
            uri.rawUserInfo != null || !policy.permits(origin, session.settings.usePrivateMode, WatchAction.READ)
        ) {
            candidate.disconnect()
            return
        }
        val old = port
        port = candidate
        documentOrigin = origin
        failPending("Watch document changed")
        old?.requestPeerClose()
        if (port !== candidate) return
        candidate.setDelegate(this)
        if (started && isWatching() && !send(candidate, JSONObject().put("type", "start"))) onDisconnect(candidate)
    }

    override fun onDisconnect(candidate: WebExtension.Port) {
        if (port !== candidate) return
        port = null
        documentOrigin = null
        failPending("Watch document disconnected")
    }

    override fun onPortMessage(message: Any, candidate: WebExtension.Port) {
        if (port !== candidate) return
        val response = decodeGeckoPortMessage(message) ?: return
        if (response.opt("type") == "paused") {
            // The content script has already stopped accepting commands in this document.
            pauseControls()
            return
        }
        val job = pending ?: return
        if (response.optLong("request", -1) != job.id) return
        if (!started || !isWatching() || !permitted(if (job.audit.operation == null) WatchAction.READ else WatchAction.VIEW)) {
            pause()
            return
        }
        val value = response.opt("data")
        val count = if (job.audit.operation == null) {
            val snapshot = value as? JSONObject
            val items = snapshot?.optJSONArray("items")
            if (snapshot?.opt("untrusted") != true || items == null || items.length() > 500) {
                failPending("Invalid Watch snapshot")
                return
            }
            items.length()
        } else job.audit.count
        pending = null
        handler.removeCallbacks(job.timeout)
        try {
            val applied = job.audit.operation == null || value == true
            audit.record(job.audit.copy(count = count, applied = applied))
            job.reply.complete(if (job.audit.operation == null) checkNotNull(value) else value == true)
        } catch (error: RuntimeException) {
            pause()
            job.reply.completeExceptionally(error)
        }
    }

    override fun close() {
        checkMainThread()
        if (closed) return
        closed = true
        pauseControls()
        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
        val old = port
        port = null
        documentOrigin = null
        old?.requestPeerClose()
    }

    private fun request(type: String, command: WatchCommand?): CompletableFuture<Any> {
        checkMainThread()
        val reply = CompletableFuture<Any>()
        val current = port
        if (closed || current == null || !started || !isWatching() || pending != null ||
            !permitted(if (command == null) WatchAction.READ else WatchAction.VIEW)) {
            reply.completeExceptionally(IllegalStateException("Watch is unavailable"))
            return reply
        }
        val id = ++sequence
        val timeout = Runnable { if (pending?.id == id) pause() }
        pending = Pending(id, WatchAuditEvent(command?.operation, command?.items?.size ?: 0, applied = false), reply, timeout)
        handler.postDelayed(timeout, 2_000)
        val message = JSONObject().put("type", type).put("request", id)
        command?.let { message.put("command", it.toJson()) }
        if (!send(current, message)) pause()
        return reply
    }

    private fun failPending(reason: String) {
        val job = pending ?: return
        pending = null
        handler.removeCallbacks(job.timeout)
        job.reply.completeExceptionally(IllegalStateException(reason))
    }

    private fun pauseControls() {
        started = false
        failPending("Watch paused")
    }

    private fun send(current: WebExtension.Port, message: JSONObject): Boolean =
        runCatching { current.postMessage(message) }.isSuccess

    private fun permitted(action: WatchAction): Boolean = policy.permits(documentOrigin, session.settings.usePrivateMode, action)

    companion object {
        private const val EXTENSION_ID = "watch-view@lemma.invalid"
        private const val NATIVE_APP = "lemma.watch_view"
        private const val SETTINGS_APP = "lemma.watch_settings"

        /** Installs runtime-wide saved filters. Ordinary tabs can read them without attaching Watch. */
        fun install(runtime: GeckoRuntime, filters: List<SavedWatchFilter> = emptyList()): GeckoResult<WebExtension> =
            install(runtime, filters, "resource://android/assets/lemma-view/")

        internal fun install(runtime: GeckoRuntime, filters: List<SavedWatchFilter>, asset: String): GeckoResult<WebExtension> {
            checkMainThread()
            require(filters.size <= 64)
            val saved = filters.toList()
            val controller = runtime.webExtensionController
            val result = GeckoResult<WebExtension>()
            val main = Handler(Looper.getMainLooper())
            controller.ensureBuiltIn(asset, EXTENSION_ID).then {
                val extension = checkNotNull(it)
                if (!extension.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(extension)
                else controller.setAllowedInPrivateBrowsing(extension, false)
            }.accept({ installed ->
                main.post {
                    try {
                        val extension = checkNotNull(installed)
                        extension.setMessageDelegate(SettingsDelegate(saved), SETTINGS_APP)
                        result.complete(extension)
                    } catch (failure: RuntimeException) {
                        result.completeExceptionally(failure)
                    }
                }
            }, { failure ->
                result.completeExceptionally(failure ?: IllegalStateException("Watch extension installation failed"))
            })
            return result
        }

        private class SettingsDelegate(private val filters: List<SavedWatchFilter>) : WebExtension.MessageDelegate {
            override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                val request = message as? JSONObject ?: return null
                if (nativeApp != SETTINGS_APP || sender.webExtension.id != EXTENSION_ID || sender.session != null ||
                    sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION || request.opt("type") != "read-filters"
                ) return null
                return GeckoResult.fromValue(settingsReply(filters))
            }
        }

        // GeckoView's one-shot native message replies carry GeckoBundles through JNI.
        internal fun settingsReply(filters: List<SavedWatchFilter>) = GeckoBundle(1).apply {
            putBundleArray("filters", filters.map { GeckoBundle.fromJSONObject(it.toJson()) }.toTypedArray())
        }

        private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper())
    }
}
