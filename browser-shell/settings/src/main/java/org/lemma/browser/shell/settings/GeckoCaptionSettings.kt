// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/** Native-only runtime policy plus caption preferences; no page or caption text comes back. */
internal object GeckoCaptionSettings {
    private const val ID = "captions@lemma.invalid"
    private const val APP = "lemma.caption_settings"
    private val bridges = mutableMapOf<GeckoRuntime, Bridge>()

    fun apply(runtime: GeckoRuntime, enabled: Boolean, languages: Set<String>, privateMode: Boolean,
              automaticDns: Boolean, onFailure: () -> Unit) {
        bridges.getOrPut(runtime) { Bridge(runtime, privateMode) }.update(enabled, languages, automaticDns, onFailure)
    }

    private class Bridge(runtime: GeckoRuntime, privateMode: Boolean) {
        private var port: WebExtension.Port? = null
        private var ready = false
        private var failed = false
        private var onFailure: () -> Unit = {}
        private var configuration = JSONObject().put("enabled", false).put("languages", JSONArray())

        init {
            val controller = runtime.webExtensionController
            controller.ensureBuiltIn("resource://android/assets/lemma-captions/", ID).accept({ extension ->
                if (extension != null) {
                    if (privateMode) controller.setAllowedInPrivateBrowsing(extension, true).accept({ updated ->
                        if (updated != null) listen(updated)
                    }, { fail() })
                    else listen(extension)
                } else fail()
            }, { fail() })
        }

        fun update(enabled: Boolean, languages: Set<String>, automaticDns: Boolean, onFailure: () -> Unit) {
            this.onFailure = onFailure
            configuration = JSONObject().put("enabled", enabled).put("languages", JSONArray(languages.toList()))
                .put("automaticDns", automaticDns)
            if (failed && (enabled || automaticDns)) onFailure()
            if (ready) port?.postMessage(configuration)
        }

        private fun fail() {
            failed = true
            if (configuration.optBoolean("enabled") || configuration.optBoolean("automaticDns")) onFailure()
        }

        private fun listen(extension: WebExtension) {
            extension.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    if (port.name != APP || port.sender.webExtension.id != ID || port.sender.session != null ||
                        port.sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION
                    ) {
                        port.disconnect()
                        return
                    }
                    this@Bridge.port = port
                    ready = false
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, port: WebExtension.Port) {
                            if (port === this@Bridge.port && message is JSONObject && message.optBoolean("runtimeError")) {
                                onFailure()
                                return
                            }
                            if (port === this@Bridge.port && message is JSONObject && message.optBoolean("ready")) {
                                ready = true
                                port.postMessage(configuration)
                            }
                        }

                        override fun onDisconnect(port: WebExtension.Port) {
                            if (port === this@Bridge.port) {
                                this@Bridge.port = null
                                ready = false
                            }
                        }
                    })
                    port.postMessage(JSONObject().put("handshake", true))
                }
            }, APP)
        }
    }
}
