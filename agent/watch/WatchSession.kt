// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import org.json.JSONObject
import org.lemma.browser.agent.decodeGeckoPortMessage
import org.lemma.browser.agent.requestPeerClose
import org.lemma.browser.core.BrowserProfile
import org.lemma.browser.core.BrowserRuntime
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.guard.NetworkDecision
import org.lemma.browser.rules.Origin
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture

enum class WatchAuditPhase { ATTEMPT, RESULT }

data class WatchAuditEvent(
    val operation: WatchOperation?, val count: Int, val applied: Boolean,
    val phase: WatchAuditPhase = WatchAuditPhase.RESULT,
)

fun interface WatchAudit {
    fun record(event: WatchAuditEvent)
}

/** Attach to the owner's selected GeckoView after mounting its session. UI thread only. */
class WatchSession internal constructor(
    private val view: GeckoView,
    private val extension: WebExtension,
    private val isWatching: () -> Boolean,
    private val audit: WatchAudit,
    private val policy: WatchPolicy,
    private val originOf: (URI) -> Origin?,
    ownerWindow: Window? = null,
    companionPanel: View? = null,
    companionMenuOpen: () -> Boolean = { false },
    private val sharedInput: LiveWatchInput? = null,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    constructor(view: WatchGeckoView, extension: WebExtension, isWatching: () -> Boolean, audit: WatchAudit, policy: WatchPolicy) :
        this(view, extension, isWatching, audit, policy, ::watchOrigin)

    private class Pending(
        val id: Long,
        val audit: WatchAuditEvent,
        val dispatch: WatchDispatch?,
        val completed: (Any) -> Unit,
        val failed: (Throwable) -> Unit,
        val canceled: () -> Boolean,
        val stillAuthorized: () -> Boolean,
        val timeout: Runnable,
    )
    private val session: GeckoSession
    private val handler = Handler(Looper.getMainLooper())
    private var port: WebExtension.Port? = null
    private var documentOrigin: Origin? = null
    private var pending: Pending? = null
    private var sequence = 0L
    private var started = false
    private var closed = false
    private var liveInput: LiveWatchInput? = sharedInput
    private val liveLifecycle = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = close()
    }

    init {
        checkMainThread()
        require(extension.id == EXTENSION_ID)
        session = requireNotNull(view.session) { "Mount the selected Gecko session before attaching Watch" }
        require(!session.settings.usePrivateMode) { "Private tabs cannot attach to Watch" }
        require(sharedInput == null || sharedInput.observes(view))
        if (view is WatchGeckoView) view.bindWatch(this)
        else {
            val window = requireNotNull(ownerWindow) { "Mount Live Watch with the owner window" }
            require(view.isAttachedToWindow && view.windowToken == window.decorView.windowToken) {
                "The selected GeckoView must be in the Live owner window"
            }
            check(liveMounts.put(view, Unit) == null) { "This GeckoView already has a Live Watch session" }
            view.addOnAttachStateChangeListener(liveLifecycle)
            liveInput = sharedInput ?: LiveWatchInput.attach(window, view, WatchInputState(), ::pauseFromView,
                companionPanel, companionMenuOpen)
        }
        try {
            session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP)
        } catch (error: RuntimeException) {
            runCatching { close() }
            throw error
        }
    }

    /** Called from the owner's Watch Start or Resume control. Filters also apply without a chat. */
    fun resumeFromOwner(): Boolean {
        checkMainThread()
        if (!available() || session.settings.usePrivateMode ||
            port != null && !permitted(WatchAction.READ)) return false
        started = true
        val current = port
        val sent = current == null || send(current, JSONObject().put("type", "start"))
        if (sent) liveInput?.state?.resumeFromOwner() else started = false
        return sent
    }

    fun pause() {
        checkMainThread()
        liveInput?.state?.pause()
        started = false
        port?.let { send(it, JSONObject().put("type", "pause")) }
        failPending("Watch paused")
    }

    internal fun pauseFromView() {
        liveInput?.state?.pause()
        if (started || pending != null) pause()
    }

    /** Returns B12 item refs and redacted names. Values are untrusted page content. */
    fun read(): CompletableFuture<JSONObject> = request(null) { it as JSONObject }

    /** Local targets for an owner-authorized Live page map, bound to this exact BF4 snapshot. */
    fun readViewTargets(): CompletableFuture<WatchViewTargets> =
        request(null, readKind = "read-view-targets") { WatchViewTargets.decode(it as JSONObject) }

    fun isMountedOn(candidate: GeckoView): Boolean = !closed && view === candidate && view.session === session

    val hasDocument: Boolean get() = !closed && port != null

    fun apply(command: WatchCommand): CompletableFuture<Boolean> = request(command) { it == true }

    fun apply(raw: JSONObject): CompletableFuture<Boolean> = apply(WatchCommand.parse(raw))

    /** Live adds Companion surface and attachment checks to Watch's own dispatch boundary. */
    fun apply(command: WatchCommand, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> =
        request(command, stillAuthorized) { it == true }

    override fun onConnect(candidate: WebExtension.Port) {
        val sender = candidate.sender
        val uri = runCatching { URI(sender.url) }.getOrNull()
        val origin = uri?.let(originOf)
        if (closed || view.session !== session || sender.session !== session || sender.webExtension.id != EXTENSION_ID || !sender.isTopLevel ||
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
        if (started && available() && !send(candidate, JSONObject().put("type", "start"))) onDisconnect(candidate)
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
        val settled = response.opt("type") == "guard-settled"
        val authorized = !job.canceled() && started && available() &&
            (settled || runCatching(job.stillAuthorized).getOrDefault(false)) &&
            permitted(if (job.dispatch == null) WatchAction.READ else WatchAction.VIEW)
        if (!authorized) {
            pause()
            return
        }
        val dispatch = job.dispatch
        if (dispatch != null) {
            when (response.opt("type")) {
                "guard-armed" -> {
                    val sent = dispatch.arm(authorized) {
                        pending === job && !job.canceled() && started && available() &&
                            runCatching(job.stillAuthorized).getOrDefault(false) &&
                            permitted(WatchAction.VIEW) &&
                            send(candidate, JSONObject().put("type", "dispatch-view").put("request", job.id))
                    }
                    if (!sent && pending === job) pause()
                }
                "guard-refused" -> if (dispatch.refuse()) complete(job, false, job.audit.count)
                "guard-settled" -> if (dispatch.finish()) complete(job, response.opt("data") == true, job.audit.count)
                "guard-lost" -> pause()
            }
            return
        }
        val snapshot = response.optJSONObject("data")
        val items = snapshot?.optJSONArray("items")
        if (snapshot?.opt("untrusted") != true || items == null || items.length() > 500) {
            failPending("Invalid Watch snapshot")
            return
        }
        complete(job, snapshot, items.length())
    }

    private fun complete(job: Pending, value: Any, count: Int) {
        val current = port
        pending = null
        handler.removeCallbacks(job.timeout)
        try {
            val applied = job.dispatch == null || value == true
            audit.record(job.audit.copy(count = count, applied = applied))
            if (port === current && started && available() && permitted(if (job.dispatch == null) WatchAction.READ else WatchAction.VIEW)) {
                job.completed(value)
            } else job.failed(IllegalStateException("Watch paused or changed document"))
        } catch (error: Exception) {
            if (port === current) pause()
            job.failed(error)
        }
    }

    override fun close() {
        checkMainThread()
        if (closed) return
        closed = true
        started = false
        if (view is WatchGeckoView) view.unbindWatch(this)
        else {
            liveMounts.remove(view)
            view.removeOnAttachStateChangeListener(liveLifecycle)
            if (sharedInput == null) liveInput?.close()
            liveInput = null
        }
        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
        val old = port
        port = null
        documentOrigin = null
        old?.requestPeerClose()
        failPending("Watch closed")
    }

    private fun <T> request(
        command: WatchCommand?,
        stillAuthorized: () -> Boolean = { true },
        readKind: String = "read",
        decode: (Any) -> T,
    ): CompletableFuture<T> {
        checkMainThread()
        val reply = CompletableFuture<T>()
        val current = port
        if (current == null || !started || !available() || pending != null ||
            !runCatching(stillAuthorized).getOrDefault(false) ||
            !permitted(if (command == null) WatchAction.READ else WatchAction.VIEW)) {
            reply.completeExceptionally(IllegalStateException("Watch is unavailable"))
            return reply
        }
        val id = ++sequence
        val timeout = Runnable { if (pending?.id == id) pause() }
        val event = WatchAuditEvent(command?.operation, command?.items?.size ?: 0, applied = false)
        val dispatch = command?.let { WatchDispatch { audit.record(event.copy(phase = WatchAuditPhase.ATTEMPT)) } }
        pending = Pending(id, event, dispatch,
            { reply.complete(decode(it)) }, { reply.completeExceptionally(it) },
            { reply.isCancelled }, stillAuthorized, timeout)
        reply.whenComplete { _, _ ->
            if (reply.isCancelled) handler.post { if (pending?.id == id) pause() }
        }
        handler.postDelayed(timeout, if (dispatch == null) 2_000 else 6_000)
        val message = JSONObject().put("type", if (dispatch == null) readKind else "prepare-view").put("request", id)
        command?.let { message.put("command", it.toJson()) }
        if (!send(current, message)) pause()
        return reply
    }

    private fun failPending(reason: String) {
        val job = pending ?: return
        pending = null
        handler.removeCallbacks(job.timeout)
        job.dispatch?.cancel()
        job.failed(IllegalStateException(reason))
    }

    private fun pauseControls() {
        liveInput?.state?.pause()
        started = false
        failPending("Watch paused")
    }

    private fun send(current: WebExtension.Port, message: JSONObject): Boolean =
        runCatching { current.postMessage(message) }.isSuccess

    private fun available(): Boolean = !closed && view.session === session && session.isOpen &&
        view.isAttachedToWindow && view.isShown && view.isEnabled && view.hasWindowFocus() &&
        (view is WatchGeckoView || liveInput?.isCurrent() == true) && isWatching()

    private fun permitted(action: WatchAction): Boolean = policy.permits(documentOrigin, session.settings.usePrivateMode, action)

    companion object {
        private const val EXTENSION_ID = "watch-view@lemma.invalid"
        private const val NATIVE_APP = "lemma.watch_view"
        private const val SETTINGS_APP = "lemma.watch_settings"
        private val liveMounts = WeakHashMap<GeckoView, Unit>()
        private val installations = WeakHashMap<GeckoRuntime, GeckoResult<WebExtension>>()

        /** Reuse the personal runtime's installed filters, settings delegate and network audit sink. */
        fun extensionForLive(view: GeckoView): GeckoResult<WebExtension> {
            checkMainThread()
            require(view.session?.settings?.usePrivateMode == false)
            val runtime = BrowserRuntime.engine(view.context, BrowserProfile.Personal)
            return installations[runtime] ?: install(runtime)
        }

        /**
         * Mount the existing guarded Watch overlay actor on the Companion's selected GeckoView.
         * The authenticated Live host supplies current listening and site policy and closes on Stop.
         */
        @JvmOverloads
        fun attachLive(
            view: GeckoView,
            ownerWindow: Window,
            extension: WebExtension,
            isListening: () -> Boolean,
            audit: WatchAudit,
            policy: WatchPolicy,
            companionPanel: View? = null,
            companionMenuOpen: () -> Boolean = { false },
            sharedInput: LiveWatchInput? = null,
        ): WatchSession = WatchSession(view, extension, isListening, audit, policy, ::watchOrigin, ownerWindow,
            companionPanel, companionMenuOpen, sharedInput)

        /** Installs runtime-wide saved filters. Ordinary tabs can read them without attaching Watch. */
        fun install(
            runtime: GeckoRuntime,
            filters: List<SavedWatchFilter> = emptyList(),
            networkAudit: NetworkAudit = NetworkAudit { },
        ): GeckoResult<WebExtension> = install(runtime, filters, "resource://android/assets/lemma-view/", networkAudit)

        internal fun install(
            runtime: GeckoRuntime, filters: List<SavedWatchFilter>, asset: String, networkAudit: NetworkAudit,
        ): GeckoResult<WebExtension> {
            checkMainThread()
            require(filters.size <= 64)
            val saved = filters.toList()
            val controller = runtime.webExtensionController
            val result = GeckoResult<WebExtension>()
            installations[runtime] = result
            val main = Handler(Looper.getMainLooper())
            controller.ensureBuiltIn(asset, EXTENSION_ID).accept({ installed ->
                main.post {
                    try {
                        val extension = checkNotNull(installed)
                        // Built-ins regain this permission on reload unless the manifest forbids it.
                        check(!extension.metaData.allowedInPrivateBrowsing) { "Watch must not run in private tabs" }
                        if (installations[runtime] === result) {
                            extension.setMessageDelegate(SettingsDelegate(saved, networkAudit), SETTINGS_APP)
                        }
                        result.complete(extension)
                    } catch (failure: RuntimeException) {
                        if (installations[runtime] === result) installations.remove(runtime)
                        result.completeExceptionally(failure)
                    }
                }
            }, { failure ->
                if (installations[runtime] === result) installations.remove(runtime)
                result.completeExceptionally(failure ?: IllegalStateException("Watch extension installation failed"))
            })
            return result
        }

        private class SettingsDelegate(
            private val filters: List<SavedWatchFilter>, private val audit: NetworkAudit,
        ) : WebExtension.MessageDelegate {
            override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                val request = message as? JSONObject ?: return null
                if (nativeApp != SETTINGS_APP || sender.webExtension.id != EXTENSION_ID || sender.session != null ||
                    sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION
                ) return null
                return when (request.opt("type")) {
                    "read-filters" -> GeckoResult.fromValue(settingsReply(filters))
                    "audit-denial" -> {
                        val reason = request.optString("reason")
                        val source = request.optString("source")
                        if (reason !in setOf("watch-view", "watch-restoration") || source !in setOf("tab", "no-tab")) return null
                        audit.record(NetworkDecision(request.optString("epoch"), request.optString("id"),
                            request.opt("method") as? String, source, null, null, NetworkAuditPhase.DENIAL, reason, 0))
                        GeckoResult.fromValue(GeckoBundle(0))
                    }
                    else -> null
                }
            }
        }

        // GeckoView's one-shot native message replies carry GeckoBundles through JNI.
        internal fun settingsReply(filters: List<SavedWatchFilter>) = GeckoBundle(1).apply {
            putBundleArray("filters", filters.map { GeckoBundle.fromJSONObject(it.toJson()) }.toTypedArray())
        }

        private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper())
    }
}
