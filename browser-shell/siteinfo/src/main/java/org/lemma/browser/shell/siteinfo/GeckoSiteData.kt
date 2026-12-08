// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.lemma.browser.shell.settings.BrowserOrigin
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

internal data class SiteDataUsage(val storageBytes: Long?, val cookies: Int?)

/** A GeckoView built-in asks the local cookie and quota services for counts only. */
internal object GeckoSiteData {
    private const val EXTENSION_ID = "site-data@lemma.invalid"
    private const val NATIVE_APP = "lemma.site_data"
    private const val ROOT = "resource://android/assets/lemma-site-data/"
    private const val TIMEOUT_MS = 5_000L
    private val readers = mutableMapOf<GeckoRuntime, Reader>()

    fun read(
        runtime: GeckoRuntime,
        origin: BrowserOrigin,
        contextId: String?,
        privateMode: Boolean,
        onResult: (SiteDataUsage?) -> Unit,
    ) {
        readers.getOrPut(runtime) { Reader(runtime) }.read(origin, contextId, privateMode, onResult)
    }

    private class Reader(runtime: GeckoRuntime) {
        private val ui = Handler(Looper.getMainLooper())
        private var nextId = 0
        private var port: WebExtension.Port? = null
        private var ready = false
        private var unavailable = false
        private val pending = mutableMapOf<Int, Query>()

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
                                    return
                                }
                                val id = message.optInt("id", -1)
                                val bytes = message.optLong("bytes", -1).takeIf { it >= 0 }
                                val cookies = message.optInt("cookies", -1).takeIf { it >= 0 }
                                finish(id, if (bytes == null && cookies == null) null else SiteDataUsage(bytes, cookies))
                            }

                            override fun onDisconnect(port: WebExtension.Port) {
                                if (port !== this@Reader.port) return
                                this@Reader.port = null
                                ready = false
                                pending.keys.toList().forEach { finish(it, null) }
                            }
                        })
                        port.postMessage(JSONObject().put("handshake", true))
                    }
                }, NATIVE_APP)
            }, { markUnavailable() })
        }

        fun read(origin: BrowserOrigin, contextId: String?, privateMode: Boolean, onResult: (SiteDataUsage?) -> Unit) {
            if (unavailable) return onResult(null)
            val id = ++nextId
            val timeout = Runnable { finish(id, null) }
            val message = JSONObject()
                .put("id", id)
                .put("origin", origin.value)
                .put("contextId", contextId.orEmpty())
                .put("privateMode", privateMode)
            pending[id] = Query(message, timeout, onResult)
            ui.postDelayed(timeout, TIMEOUT_MS)
            if (ready) port?.postMessage(message)
        }

        private fun finish(id: Int, usage: SiteDataUsage?) {
            val query = pending.remove(id) ?: return
            ui.removeCallbacks(query.timeout)
            query.onResult(usage)
        }

        private fun markUnavailable() {
            unavailable = true
            pending.keys.toList().forEach { finish(it, null) }
        }

        private data class Query(
            val message: JSONObject,
            val timeout: Runnable,
            val onResult: (SiteDataUsage?) -> Unit,
        )
    }
}
