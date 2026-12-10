// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.lemma.browser.shell.settings.BrowserOrigin
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

internal data class SiteDataUsage(val storageBytes: Long?, val cookies: Int?)
internal data class SitePlayback(val origin: BrowserOrigin, val contextId: String, val privateMode: Boolean)

/** Native-only site totals and capture revocation in the explicitly owned Gecko session. */
internal object GeckoSiteData {
    private const val EXTENSION_ID = "site-data@lemma.invalid"
    private const val NATIVE_APP = "lemma.site_data"
    private const val ROOT = "resource://android/assets/lemma-site-data/"
    private const val TIMEOUT_MS = 5_000L
    private val readers = mutableMapOf<GeckoRuntime, Reader>()

    fun observePlayback(runtime: GeckoRuntime, sessionId: String, onPlayback: (SitePlayback) -> Unit): AutoCloseable =
        readers.getOrPut(runtime) { Reader(runtime) }.observePlayback(sessionId, onPlayback)

    fun observeAudibility(runtime: GeckoRuntime, sessionId: String, changed: (Boolean) -> Unit): AutoCloseable =
        readers.getOrPut(runtime) { Reader(runtime) }.observeAudibility(sessionId, changed)

    fun pickerStepBase(runtime: GeckoRuntime, sessionId: String, picker: JSONObject, result: (Double?) -> Unit) {
        readers.getOrPut(runtime) { Reader(runtime) }.request(JSONObject()
            .put("operation", "pickerStepBase").put("sessionId", sessionId).put("picker", picker)) { response ->
            result((response?.opt("base") as? Number)?.toDouble()?.takeIf { it.isFinite() })
        }
    }

    fun safeBrowsingStatus(runtime: GeckoRuntime, onResult: (String?) -> Unit) {
        readers.getOrPut(runtime) { Reader(runtime) }.request(JSONObject().put("operation", "safeBrowsingStatus")) { message ->
            onResult(message?.optString("status"))
        }
    }

    fun read(
        runtime: GeckoRuntime,
        origin: BrowserOrigin,
        contextId: String?,
        privateMode: Boolean,
        onResult: (SiteDataUsage?) -> Unit,
    ) {
        readers.getOrPut(runtime) { Reader(runtime) }.read(origin, contextId, privateMode, onResult)
    }

    fun revokeCapture(runtime: GeckoRuntime, sessionId: String, origin: BrowserOrigin, contextId: String?,
                      privateMode: Boolean, cameraOff: Boolean, microphoneOff: Boolean, onResult: (Boolean) -> Unit) {
        readers.getOrPut(runtime) { Reader(runtime) }.request(JSONObject()
            .put("operation", "revokeCapture").put("sessionId", sessionId).put("origin", origin.value)
            .put("contextId", contextId.orEmpty()).put("privateMode", privateMode)
            .put("cameraOff", cameraOff).put("microphoneOff", microphoneOff)) { message ->
            onResult(message?.optBoolean("ok") == true)
        }
    }

    private class Reader(runtime: GeckoRuntime) {
        private val ui = Handler(Looper.getMainLooper())
        private var nextId = 0
        private var port: WebExtension.Port? = null
        private var ready = false
        private var unavailable = false
        private val pending = mutableMapOf<Int, Query>()
        private val playback = mutableMapOf<String, (SitePlayback) -> Unit>()
        private class AudibleObserver(val changed: (Boolean) -> Unit, var revision: Long = 0)
        private val audibility = mutableMapOf<String, AudibleObserver>()

        init {
            runtime.webExtensionController.ensureBuiltIn(ROOT, EXTENSION_ID).accept({ extension ->
                if (extension == null) markUnavailable()
                else extension.setMessageDelegate(object : WebExtension.MessageDelegate {
                    override fun onConnect(port: WebExtension.Port) {
                        if (port.name != NATIVE_APP || port.sender.webExtension.id != EXTENSION_ID ||
                            port.sender.session != null ||
                            port.sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION
                        ) {
                            port.disconnect()
                            return
                        }
                        this@Reader.port = port
                        ready = false
                        port.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                if (port !== this@Reader.port || message !is JSONObject) return
                                if (!ready && message.optBoolean("ready")) {
                                    ready = true
                                    pending.values.forEach { port.postMessage(it.message) }
                                    playback.keys.forEach { watchMedia(it, true) }
                                    audibility.keys.forEach { watchAudibility(it, true) }
                                    return
                                }
                                if (ready && message.optString("event") == "mediaStarted") {
                                    mediaStarted(message)
                                    return
                                }
                                if (ready && message.optString("event") == "audibilityChanged") {
                                    readAudibility(message.optString("sessionId"))
                                    return
                                }
                                val id = message.optInt("id", -1)
                                finish(id, message)
                            }

                            override fun onDisconnect(port: WebExtension.Port) {
                                if (port !== this@Reader.port) return
                                this@Reader.port = null
                                ready = false
                                pending.keys.toList().forEach { finish(it, null) }
                                audibility.values.forEach { it.revision++; it.changed(false) }
                            }
                        })
                        port.postMessage(JSONObject().put("handshake", true))
                    }
                }, NATIVE_APP)
            }, { markUnavailable() })
        }

        fun observePlayback(sessionId: String, onPlayback: (SitePlayback) -> Unit): AutoCloseable {
            playback[sessionId] = onPlayback
            if (ready) watchMedia(sessionId, true)
            return AutoCloseable {
                if (playback[sessionId] === onPlayback) {
                    playback.remove(sessionId)
                    if (ready) watchMedia(sessionId, false)
                }
            }
        }

        fun observeAudibility(sessionId: String, changed: (Boolean) -> Unit): AutoCloseable {
            val observer = AudibleObserver(changed)
            audibility[sessionId] = observer
            if (ready) watchAudibility(sessionId, true)
            return AutoCloseable {
                if (audibility[sessionId] === observer) {
                    audibility.remove(sessionId)
                    if (ready) watchAudibility(sessionId, false)
                }
            }
        }

        private fun watchAudibility(sessionId: String, enabled: Boolean) {
            request(JSONObject().put("operation", "watchAudibility").put("sessionId", sessionId).put("enabled", enabled)) {
                if (enabled) readAudibility(sessionId)
            }
        }

        private fun readAudibility(sessionId: String) {
            val observer = audibility[sessionId] ?: return
            val revision = ++observer.revision
            request(JSONObject().put("operation", "audibility").put("sessionId", sessionId)) { response ->
                if (audibility[sessionId] === observer && observer.revision == revision) {
                    observer.changed(response?.opt("audible") == true)
                }
            }
        }

        private fun watchMedia(sessionId: String, enabled: Boolean) {
            request(JSONObject().put("operation", "watchMedia").put("sessionId", sessionId).put("enabled", enabled)) {}
        }

        private fun mediaStarted(message: JSONObject) {
            val sessionId = message.optString("sessionId")
            val callback = playback[sessionId] ?: return
            val origin = BrowserOrigin.parse(message.optString("origin")) ?: return
            val event = SitePlayback(origin, message.optString("contextId"), message.optBoolean("privateMode"))
            // Revalidate in the parent after crossing the native port: navigation or tab switching
            // must not turn an old playback event into a permission prompt on a new document.
            request(JSONObject().put("operation", "validateMedia").put("sessionId", sessionId)
                .put("origin", origin.value).put("contextId", event.contextId).put("privateMode", event.privateMode)
                .put("documentId", message.optString("documentId"))) { response ->
                if (response?.optBoolean("ok") == true && playback[sessionId] === callback) callback(event)
            }
        }

        fun read(origin: BrowserOrigin, contextId: String?, privateMode: Boolean, onResult: (SiteDataUsage?) -> Unit) {
            val message = JSONObject()
                .put("origin", origin.value)
                .put("contextId", contextId.orEmpty())
                .put("privateMode", privateMode)
            request(message) { response ->
                val bytes = response?.optLong("bytes", -1)?.takeIf { it >= 0 }
                val cookies = response?.optInt("cookies", -1)?.takeIf { it >= 0 }
                onResult(if (bytes == null && cookies == null) null else SiteDataUsage(bytes, cookies))
            }
        }

        fun request(message: JSONObject, onResult: (JSONObject?) -> Unit) {
            if (unavailable) return onResult(null)
            val id = ++nextId
            val timeout = Runnable { finish(id, null) }
            message.put("id", id)
            pending[id] = Query(message, timeout, onResult)
            ui.postDelayed(timeout, TIMEOUT_MS)
            if (ready) port?.postMessage(message)
        }

        private fun finish(id: Int, response: JSONObject?) {
            val query = pending.remove(id) ?: return
            ui.removeCallbacks(query.timeout)
            query.onResult(response)
        }

        private fun markUnavailable() {
            unavailable = true
            pending.keys.toList().forEach { finish(it, null) }
        }

        private data class Query(
            val message: JSONObject,
            val timeout: Runnable,
            val onResult: (JSONObject?) -> Unit,
        )
    }
}
