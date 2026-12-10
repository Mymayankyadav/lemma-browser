// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.util.WeakHashMap

internal class GeckoDocumentTranslation(
    context: Context,
    session: GeckoSession,
    runtime: GeckoRuntime,
    privateMode: Boolean,
    changed: () -> Unit,
) : AutoCloseable {
    data class Document(val id: String, val url: String)
    enum class Result { STARTED, STALE, NEEDS_MODEL, UNAVAILABLE }

    // This package-private ID is the chrome window name in the pinned GeckoView release.
    private val sessionId = runCatching {
        val getter = GeckoSession::class.java.getDeclaredMethod("getId").apply { isAccessible = true }
        (getter.invoke(session) as? String)?.takeIf { SESSION_ID.matches(it) }
    }.getOrNull()
    private val channel = if (sessionId != null && (!privateMode || isPrivateProcess(context))) {
        TranslationChannel.get(runtime, privateMode)
    } else null
    private val observer = channel?.observe(changed)
    private val privatePage = privateMode
    private var closed = false

    val ready get() = !closed && channel?.ready == true

    fun capture(url: String, receive: (Document?) -> Unit) {
        send("capture", url, JSONObject()) { response ->
            if (!closed) {
                val id = response?.optString("status")?.takeIf(DOCUMENT_ID::matches)
                receive(id?.let { Document(it, url) })
            }
        }
    }

    fun translate(document: Document, pair: LanguagePair, allowDownload: Boolean, receive: (Result, Long) -> Unit) {
        send("translate", document.url, JSONObject()
            .put("documentId", document.id)
            .put("source", pair.from)
            .put("target", pair.to)
            .put("allowDownload", allowDownload)) { response ->
            val result = when (response?.optString("status")) {
                "started" -> Result.STARTED
                "stale" -> Result.STALE
                "needs-model" -> Result.NEEDS_MODEL
                else -> Result.UNAVAILABLE
            }
            receive(result, response?.optLong("modelBytes") ?: 0L)
        }
    }

    private fun send(action: String, url: String, payload: JSONObject, receive: (JSONObject?) -> Unit) {
        if (!ready || channel == null || sessionId == null) {
            receive(null)
            return
        }
        channel.send(payload.put("action", action)
            .put("url", url)
            .put("sessionId", sessionId)
            .put("privateMode", privatePage), receive)
    }

    override fun close() {
        closed = true
        observer?.close()
    }

    private companion object {
        val SESSION_ID = Regex("[a-f0-9]{32}")
        val DOCUMENT_ID = Regex("[0-9]{1,20}")

        fun isPrivateProcess(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            Application.getProcessName() == "${context.packageName}:lemma_private"
    }
}

private class TranslationChannel(runtime: GeckoRuntime, privateMode: Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = linkedSetOf<() -> Unit>()
    private val pending = mutableMapOf<Int, (JSONObject?) -> Unit>()
    private var requestId = 0
    private var port: WebExtension.Port? = null
    val ready get() = port != null

    init {
        val registry = runtime.webExtensionController
        registry.ensureBuiltIn(ASSET, EXTENSION_ID).then { installed ->
            val addon = checkNotNull(installed)
            check(addon.isBuiltIn && addon.id == EXTENSION_ID)
            if (!privateMode || addon.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(addon)
            else registry.setAllowedInPrivateBrowsing(addon, true)
        }.accept({ addon ->
            addon?.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onConnect(candidate: WebExtension.Port) {
                    val sender = candidate.sender
                    if (sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION ||
                        sender.session != null || !sender.webExtension.isBuiltIn || sender.webExtension.id != EXTENSION_ID) {
                        candidate.disconnect()
                        return
                    }
                    port?.disconnect()
                    port = candidate
                    candidate.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, source: WebExtension.Port) {
                            if (source !== port) return
                            val data = message as? JSONObject ?: return
                            pending.remove(data.optInt("id"))?.invoke(data)
                        }

                        override fun onDisconnect(source: WebExtension.Port) {
                            if (port !== source) return
                            port = null
                            val replies = pending.values.toList()
                            pending.clear()
                            replies.forEach { it(null) }
                            notifyAvailability()
                        }
                    })
                    notifyAvailability()
                }
            }, NATIVE_NAME)
        }, {})
    }

    fun observe(changed: () -> Unit): AutoCloseable {
        listeners += changed
        return AutoCloseable { listeners -= changed }
    }

    fun send(payload: JSONObject, receive: (JSONObject?) -> Unit) {
        val active = port ?: return receive(null)
        val id = ++requestId
        pending[id] = receive
        main.postDelayed({ pending.remove(id)?.invoke(null) }, REPLY_TIMEOUT_MILLIS)
        if (runCatching { active.postMessage(payload.put("id", id)) }.isFailure) {
            pending.remove(id)?.invoke(null)
        }
    }

    private fun notifyAvailability() { listeners.toList().forEach { it() } }

    companion object {
        private const val ASSET = "resource://android/assets/extensions/lemma-page-translations/"
        private const val EXTENSION_ID = "page-translations@lemma.invalid"
        private const val NATIVE_NAME = "lemmaPageTranslations"
        private const val REPLY_TIMEOUT_MILLIS = 120_000L
        private val instances = WeakHashMap<GeckoRuntime, TranslationChannel>()

        fun get(runtime: GeckoRuntime, privateMode: Boolean): TranslationChannel =
            instances.getOrPut(runtime) { TranslationChannel(runtime, privateMode) }
    }
}
