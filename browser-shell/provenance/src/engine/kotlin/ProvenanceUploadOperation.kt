// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.guard.AuditChannel
import org.lemma.browser.guard.DriveScope
import org.lemma.browser.guard.GuardChannel
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.lookups.LensUploadPermit
import org.lemma.browser.lookups.ProvenanceRun
import org.lemma.browser.rules.Decision
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/** Runs only in the isolated provenance service. The unattended document guard never permits POST. */
internal class ProvenanceUploadOperation(
    private val runtime: GeckoRuntime,
    private val guard: NetworkGuard,
    private val audit: AuditChannel,
    input: Bundle,
    private val complete: (JSONObject?) -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val authority = checkNotNull(input.getBinder("authority"))
    private val length = input.getInt("length").also { require(it in 4..ProvenanceRun.MAX_JPEG_BYTES) }
    private var connection: WebExtension.Port? = null
    private var closed = false
    private var configured = false
    private var opened = false
    private var held = false
    private var vote: GeckoResult<Decision>? = null
    private var offset = 0
    private var readingPage = false

    fun start() {
        allowed("prepare").accept({ permitted -> main.post { prepare(permitted) } }, { main.post { finish(null) } })
    }

    private fun prepare(permitted: Boolean?) {
        if (closed) return
        if (permitted != true) { finish(null); return }
        val controller = runtime.webExtensionController
        controller.ensureBuiltIn("resource://android/assets/lemma-lens-upload/", EXTENSION).then { initial ->
            val installed = checkNotNull(initial)
            if (installed.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(installed)
            else controller.setAllowedInPrivateBrowsing(installed, true)
        }.accept({ installed ->
            main.post {
                if (!closed && installed != null) {
                    attach(installed, this)
                    configure()
                }
            }
        }, { main.post { finish(null) } })
    }

    private fun configure() {
        // There is no remote page in this runtime. A second blocking listener restricts this operation
        // to its single, exact anonymous POST, including the path and the absence of a query.
        val route = JSONObject().put("url", LensUploadPermit.ENDPOINT).put("method", "POST").put("action", "upload")
        val config = JSONObject().put("site", LensUploadPermit.ORIGIN).put("safe", JSONArray())
            .put("guarded", JSONArray().put(route)).put("gatewayHosts", JSONArray())
        val scope = DriveScope(config, audit) { initiator, destination, action ->
            if (closed || !opened || offset != length || held || initiator != LensUploadPermit.ORIGIN ||
                destination != LensUploadPermit.ORIGIN || action != "upload"
            ) GeckoResult.fromValue(Decision.BLOCKED)
            else {
                held = true
                allowed("release").then { granted ->
                    if (closed || granted != true) GeckoResult.fromValue(Decision.BLOCKED)
                    else GeckoResult<Decision>().also {
                        vote = it
                        post(JSONObject().put("type", "grant"))
                    }
                }
            }
        }
        guard.drive(scope).accept({
            if (!closed) {
                guard.watchSession { finish(null) }
                configured = true
                openWhenReady()
            }
        }, { finish(null) })
    }

    private fun allowed(phase: String): GeckoResult<Boolean> = GuardChannel.call(authority, GuardChannel.EVALUATE,
        Bundle().apply { putString("phase", phase) }).map { it?.getBoolean("allowed") == true }

    private fun connected(port: WebExtension.Port) {
        connection = port
        openWhenReady()
    }

    private fun openWhenReady() {
        if (opened || !configured || connection == null || closed) return
        opened = true
        post(JSONObject().put("type", "open").put("length", length))
    }

    private fun sendPage() {
        if (closed || readingPage || offset >= length) return
        readingPage = true
        GuardChannel.call(authority, GuardChannel.TEXT_PAGE, Bundle().apply { putInt("offset", offset) }).accept({ payload ->
            if (closed) return@accept
            val bytes = payload?.getByteArray("jpeg")
            if (bytes == null || bytes.size != minOf(length - offset, LensUploadPermit.PAGE_BYTES)) {
                finish(null)
                return@accept
            }
            val page = JSONObject().put("type", "pixels").put("offset", offset)
                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
            bytes.fill(0)
            offset += bytes.size
            post(page)
        }, { finish(null) })
    }

    private fun receive(message: Any, port: WebExtension.Port) {
        if (closed || port !== connection || message !is JSONObject) return
        when (message.optString("type")) {
            "staging" -> if (opened && offset == 0 && !readingPage) sendPage()
            "accepted" -> {
                if (!readingPage || message.optInt("offset", -1) != offset) { finish(null); return }
                readingPage = false
                sendPage()
            }
            "granted" -> {
                val pending = vote ?: return
                vote = null
                pending.complete(if (message.optBoolean("ok")) Decision.ALLOW else Decision.BLOCKED)
            }
            "result" -> {
                val receipt = LensUploadPermit.receipt(message.optString("location"))
                finish(if (held && offset == length && receipt != null) JSONObject().put("receipt", receipt.toASCIIString()) else null)
            }
        }
    }

    private fun post(message: JSONObject) {
        try {
            checkNotNull(connection).postMessage(message)
        } catch (_: RuntimeException) {
            finish(null)
        }
    }

    private fun finish(result: JSONObject?) {
        if (closed) return
        close()
        complete(result)
    }

    override fun close() {
        if (closed) return
        closed = true
        vote?.complete(Decision.BLOCKED)
        vote = null
        detach(this)
        connection = null
    }

    /** The isolated process keeps an idle port for the next tap. Disconnecting retires its old channel. */
    private companion object : WebExtension.MessageDelegate, WebExtension.PortDelegate {
        const val EXTENSION = "provenance-lens-upload@lemma.invalid"
        const val APP = "lemma.lens_upload"
        var operation: ProvenanceUploadOperation? = null
        var bridge: WebExtension.Port? = null

        fun attach(extension: WebExtension, owner: ProvenanceUploadOperation) {
            check(operation == null)
            operation = owner
            extension.setMessageDelegate(this, APP)
            bridge?.let(owner::connected)
        }

        fun detach(owner: ProvenanceUploadOperation) {
            if (operation !== owner) return
            operation = null
            val retiring = bridge
            bridge = null
            retiring?.disconnect()
        }

        override fun onConnect(port: WebExtension.Port) {
            val sender = port.sender
            if (bridge != null || port.name != APP || sender.session != null || sender.webExtension.id != EXTENSION ||
                sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION) {
                port.disconnect()
                return
            }
            bridge = port
            port.setDelegate(this)
            operation?.connected(port)
        }

        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            if (port === bridge) operation?.receive(message, port)
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (port !== bridge) return
            bridge = null
            operation?.finish(null)
        }
    }
}
