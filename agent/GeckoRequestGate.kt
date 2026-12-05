// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Bridges a verified top-level content port to the extension's blocking request listener. */
internal object GeckoRequestGate : WebExtension.MessageDelegate {
    private const val APP = "lemma.request_hold"
    private const val EXTENSION = "page-map@lemma.invalid"
    private val waiting = mutableMapOf<String, Binding>()

    fun arm(
        extension: WebExtension,
        mapper: PageMapper,
        context: StepContext,
        network: GuardLease,
        allowsUri: (URI) -> Boolean,
        expected: RequestEndpoint?,
        canFollowRedirect: (URI, URI) -> Boolean,
    ): CompletionStage<RequestApprovalLease?> {
        extension.setMessageDelegate(this, APP)
        val binding = Binding(UUID.randomUUID().toString(), context, network, allowsUri, expected, canFollowRedirect)
        waiting[binding.token] = binding
        return mapper.holdRequest(binding.token).handle { ready, _ ->
            if (ready == true && binding.port != null) binding.lease
            else {
                binding.lease.cancel()
                null
            }
        }
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (sender.webExtension.id != EXTENSION || sender.session != null ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION
        ) {
            port.disconnect()
            return
        }
        port.setDelegate(object : WebExtension.PortDelegate {
            private var binding: Binding? = null

            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                if (message !is JSONObject) return port.disconnect()
                val owner = binding
                if (owner == null) {
                    val pending = waiting.remove(message.optString("token"))
                    if (message.optString("type") != "bind" || pending == null ||
                        message.optInt("tab", -1) < 0 || uri(message.optString("page")) != pending.context.page
                    ) {
                        pending?.lease?.cancel()
                        port.disconnect()
                        return
                    }
                    binding = pending
                    pending.bind(port)
                } else owner.receive(message)
            }

            override fun onDisconnect(port: WebExtension.Port) {
                binding?.disconnected(port)
            }
        })
    }

    private class Binding(
        val token: String,
        val context: StepContext,
        private val network: GuardLease,
        private val allowsUri: (URI) -> Boolean,
        private val expected: RequestEndpoint?,
        private val canFollowRedirect: (URI, URI) -> Boolean,
    ) : GuardLease {
        val lease = RequestApprovalLease(context, this, expected, ::dispatch)
        private val delivered = CompletableFuture<Boolean>()
        private val dispatched = CompletableFuture<Boolean>()
        var port: WebExtension.Port? = null
            private set
        private var requestId: String? = null
        private var lastHop = 0
        private var canceled = false

        fun bind(port: WebExtension.Port) {
            this.port = port
            val endpoint = expected?.uri ?: context.destination ?: context.page
            val form = context.target?.formMethod
            post(JSONObject().put("type", "bound").put("endpoint", endpoint.toASCIIString())
                .put("method", form?.uppercase(Locale.ROOT) ?: expected?.method).put("form", form != null))
        }

        fun receive(message: JSONObject) {
            if (canceled || port == null) return
            val id = message.optString("requestId")
            when (message.optString("type")) {
                "dispatch" -> dispatched.complete(true)
                "held" -> {
                    val url = uri(message.optString("url"))
                    val fields = fields(message)
                    if (id.length !in 1..128 || requestId != null || url == null || fields == null ||
                        !runCatching { allowsUri(url) }.getOrDefault(false)
                    ) {
                        lease.cancel()
                        return
                    }
                    requestId = id
                    lease.hold(context.tabId, message.optString("method"), url, fields).whenComplete { allow, _ ->
                        post(JSONObject().put("type", "decision").put("requestId", id).put("allow", allow == true))
                        if (allow != true) lease.cancel()
                    }
                }
                "delivered" -> {
                    if (requestId != null && id == requestId) delivered.complete(true)
                }
                "settled" -> {
                    if (id != requestId || requestId == null) return
                    closePort()
                    delivered.complete(message.optBoolean("sent"))
                }
                "redirect" -> {
                    val hop = message.optInt("hop")
                    val from = uri(message.optString("from"))
                    val to = uri(message.optString("url"))
                    if (id != requestId || requestId == null || hop !in (lastHop + 1)..8) return
                    lastHop = hop
                    val allowed = from != null && to != null && message.optString("method") in setOf("GET", "HEAD") &&
                        runCatching { allowsUri(to) && canFollowRedirect(from, to) }.getOrDefault(false)
                    post(JSONObject().put("type", "redirect-decision").put("requestId", id).put("hop", hop)
                        .put("allow", allowed))
                }
            }
        }

        fun disconnected(port: WebExtension.Port) {
            if (this.port !== port) return
            this.port = null
            if (!delivered.getNow(false)) lease.cancel()
            else lease.transportClosed.complete(Unit)
        }

        override fun finish(): CompletionStage<Boolean> = delivered.thenCompose { sent ->
            if (sent) network.finish() else CompletableFuture.completedFuture(false)
        }

        override fun cancel() {
            if (canceled) return
            canceled = true
            closePort()
            try {
                network.cancel()
            } finally {
                dispatched.complete(false)
                delivered.complete(false)
            }
        }

        private fun dispatch(): CompletionStage<Boolean> {
            if (canceled || port == null) dispatched.complete(false)
            else post(JSONObject().put("type", "dispatch"))
            return dispatched
        }

        private fun closePort() {
            waiting.remove(token)
            val previous = port
            port = null
            runCatching { previous?.disconnect() }
            lease.transportClosed.complete(Unit)
        }

        private fun post(message: JSONObject) {
            try {
                port?.postMessage(message)
            } catch (_: RuntimeException) {
                if (delivered.getNow(false)) closePort() else lease.cancel()
            }
        }

        private fun fields(message: JSONObject): List<RequestField>? {
            val fields = message.optJSONArray("fields") ?: return null
            if (fields.length() > 40) return null
            return (0 until fields.length()).map { index ->
                val pair = fields.optJSONArray(index) ?: return null
                if (pair.length() != 3) return null
                val type = PreviewValueType.entries.firstOrNull { it.wireName == pair.opt(2) } ?: return null
                RequestField(pair.opt(0) as? String ?: return null, pair.opt(1) as? String ?: return null, type)
            }
        }
    }

    private fun uri(text: String): URI? = runCatching { URI(text).takeIf(URI::isWebUri) }.getOrNull()
}
