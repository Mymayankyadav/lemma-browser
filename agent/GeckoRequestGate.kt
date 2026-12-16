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
    private const val RETIRE_TIMEOUT_MS = 4_000L
    private val workerProofPhases = setOf(
        "click-observed", "candidate-observed", "candidate-ineligible", "proof-started", "proof-channel",
        "proof-channel-context", "proof-worker-flag", "proof-document", "proof-private-partition", "proof-principal",
        "proof-scope", "proof-registration", "proof-controller", "proof-proved", "proof-unavailable",
        "capture-refused", "body-refused", "mime-refused", "mime-read", "waiting-for-click", "click-refused",
        "preview-started", "preview-refused", "preview-ready",
    )
    private val waiting = mutableMapOf<String, Binding>()
    private val scheduler = AndroidDriveScheduler()

    fun arm(
        extension: WebExtension,
        mapper: PageMapper,
        context: StepContext,
        network: GuardLease,
        allowsUri: (URI) -> Boolean,
        expected: RequestEndpoint?,
        captureLiveWrite: Boolean,
        mayOwnWorker: Boolean,
        fence: OwnedWriteFence?,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> {
        val target = context.target ?: return CompletableFuture.completedFuture(null)
        extension.setMessageDelegate(this, APP)
        val binding = Binding(UUID.randomUUID().toString(), context, network, allowsUri, expected,
            captureLiveWrite, mayOwnWorker, fence, armRedirect,
            mapper.onProofResult?.let { report ->
                { phase: String -> runCatching { report("request-proof", phase) } }
            })
        waiting[binding.token] = binding
        return mapper.holdRequest(binding.token, target).handle { ready, _ ->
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
            private var refused = false

            private fun refuse() {
                refused = true
                binding?.disconnected(port)
                port.requestPeerClose()
            }

            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                if (refused) return
                val reply = decodeGeckoPortMessage(message) ?: return refuse()
                val owner = binding
                if (owner == null) {
                    val pending = waiting.remove(reply.optString("token"))
                    val target = pending?.context?.target
                    val frame = target?.frameReceiver
                    val exactFrame = if (frame == null) {
                        !reply.has("frameId") && !reply.has("documentId") && !reply.has("frameOrigin")
                    } else {
                        reply.optInt("frameId", -1) == frame.id && reply.opt("documentId") == frame.document &&
                            reply.opt("frameOrigin") == target?.frameOrigin
                    }
                    if (reply.optString("type") != "bind" || pending == null ||
                        reply.optInt("tab", -1) < 0 || uri(reply.optString("page")) != pending.context.page || !exactFrame
                    ) {
                        pending?.lease?.cancel()
                        refuse()
                        return
                    }
                    binding = pending
                    pending.bind(port, reply.optInt("tab", -1))
                } else owner.receive(reply)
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
        private val captureLiveWrite: Boolean,
        private val mayOwnWorker: Boolean,
        private val fence: OwnedWriteFence?,
        private val armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
        private val workerProofTrace: ((String) -> Unit)?,
    ) : GuardLease {
        private class Redirect(val hop: Int, val guard: GuardLease) {
            var checking = false
        }

        private enum class ReleaseStage { SCREENING, AUDITING, FINAL_SCREENING, COMPLETE }

        private class PreviewCheck(val id: Int, val expiresAt: Long) {
            val result = CompletableFuture<Boolean>()
            var deadline: AutoCloseable? = null

            fun complete(safe: Boolean) {
                deadline?.close()
                result.complete(safe)
            }
        }

        private val delivered = CompletableFuture<Boolean>()
        val lease = RequestApprovalLease(context, this, expected, ::dispatch, delivered, settleCancellation = true,
            previewScreen = ::screenPreview, captureLiveWrite = captureLiveWrite)
        private val originalChecked = delivered.thenCompose { sent ->
            if (sent) network.finish() else CompletableFuture.completedFuture(false)
        }
        private var redirectChecked: CompletionStage<Boolean> = originalChecked
        private val dispatched = CompletableFuture<Boolean>()
        var port: WebExtension.Port? = null
            private set
        private var requestId: String? = null
        private var previewSequence = 0
        private var previewCheck: PreviewCheck? = null
        private var releaseStage = ReleaseStage.SCREENING
        private var lastHop = 0
        private var redirect: Redirect? = null
        private var canceled = false
        private var retirement: AutoCloseable? = null

        fun bind(port: WebExtension.Port, tab: Int) {
            this.port = port
            if (fence?.bind(tab) == false) { lease.cancel(); return }
            val endpoint = expected?.uri ?: context.destination ?: context.page
            val form = context.target?.formMethod
            post(JSONObject().put("type", "bound").put("endpoint", endpoint.toASCIIString())
                .put("method", form?.uppercase(Locale.ROOT) ?: expected?.method).put("form", form != null)
                .put("captureLiveWrite", captureLiveWrite).put("worker", mayOwnWorker).put("cooperative", fence != null)
                .put("workerProofTrace", workerProofTrace != null))
        }

        fun receive(message: JSONObject) {
            if (port == null) return
            val id = message.optString("requestId")
            if (canceled) {
                if (retirement == null || requestId == null || id != requestId) return
                when (message.optString("type")) {
                    "delivered" -> finishRetirement(true)
                    "settled", "retired" -> (message.opt("sent") as? Boolean)?.let(::finishRetirement)
                }
                return
            }
            when (message.optString("type")) {
                "worker-proof" -> {
                    val phase = message.optString("phase")
                    if (phase in workerProofPhases) runCatching { workerProofTrace?.invoke(phase) }
                }
                "dispatch" -> if (fence?.activate() != false) dispatched.complete(true) else lease.cancel()
                "held" -> {
                    workerProofTrace?.invoke("held-received")
                    val url = uri(message.optString("url"))
                    val fields = fields(message, "fields")
                    val maskedQuery = fields(message, "queryFields")
                    val sourceVisible = message.opt("sourceVisible") as? Boolean
                    val cropProof = message.opt("cropProof") as? String
                    if (id.length !in 1..128 || requestId != null || url == null || fields == null || sourceVisible == null ||
                        cropProof == null || !lease.matchesPreviewCrop(cropProof) ||
                        (message.has("queryFields") && maskedQuery == null) ||
                        !runCatching { allowsUri(url) }.getOrDefault(false) || !lease.bindReleaseScreening(id)
                    ) {
                        workerProofTrace?.invoke("held-refused")
                        lease.cancel()
                        return
                    }
                    if (fence?.requiresPasskey == true && !lease.needsReleaseConfirmation()) {
                        lease.cancel()
                        return
                    }
                    requestId = id
                    // The held message follows the content script's safeUrl check of the actual locator.
                    val displayAddress = uri(url.toASCIIString().substringBefore('?').substringBefore('#').take(240))
                    val admitted = fence?.capture(OwnedWriteFence.Request(id, message.optString("method"), url,
                        message.optInt("tab", -2)), message.opt("worker") == true) ?: CompletableFuture.completedFuture(true)
                    admitted.onUi { safe, failure ->
                        if (safe != true || failure != null || canceled || port == null) {
                            workerProofTrace?.invoke("hold-refused")
                            lease.cancel()
                            return@onUi
                        }
                        workerProofTrace?.invoke("hold-admitted")
                        lease.hold(context.tabId, message.optString("method"), url, fields, maskedQuery, displayAddress, sourceVisible, cropProof)
                            .whenComplete { allow, _ ->
                                workerProofTrace?.invoke(if (allow == true) "release-approved" else "release-denied")
                                val decision = JSONObject().put("type", "decision").put("requestId", id).put("allow", allow == true)
                                if (allow == true && lease.needsReleaseConfirmation()) decision.put("confirmRelease", true)
                                post(decision)
                                if (allow != true) lease.cancel()
                            }
                    }
                }
                "approval-refreshed" -> {
                    val check = previewCheck ?: return
                    if (id != requestId || message.optInt("check", -1) != check.id) return
                    val proof = message.opt("cropProof") as? String
                    finishPreview(scheduler.nowMillis() < check.expiresAt && proof != null &&
                        lease.matchesPreviewCrop(proof) && lease.hasPendingPreview())
                }
                "release-screened" -> {
                    if (id == requestId && releaseStage == ReleaseStage.SCREENING) receiveReleaseScreening(id, message)
                }
                "release-final-screened" -> {
                    if (id == requestId && releaseStage == ReleaseStage.FINAL_SCREENING) authorizeRelease(id, message)
                }
                "delivered" -> {
                    if (requestId != null && id == requestId) receiveReceipt(true)
                }
                "settled" -> {
                    if (id != requestId || requestId == null) return
                    closePort()
                    receiveReceipt(message.optBoolean("sent"))
                }
                "redirect" -> {
                    if (id != requestId || requestId == null) return
                    val hop = message.optInt("hop")
                    val from = uri(message.optString("from"))
                    val to = uri(message.optString("url"))
                    if (hop != lastHop + 1 || hop > 8 || redirect?.checking == false) return
                    lastHop = hop
                    if (from != null && to != null && message.optString("method") in setOf("GET", "HEAD")) {
                        authorizeRedirect(id, hop, from, to)
                    } else redirectDecision(id, hop, false)
                }
                "redirect-settled" -> {
                    if (id != requestId || requestId == null) return
                    val current = redirect ?: return
                    if (current.hop == message.optInt("hop") && !current.checking) {
                        settleRedirect(current, message.optBoolean("sent"))
                    }
                }
            }
        }

        private fun receiveReleaseScreening(id: String, message: JSONObject) {
            workerProofTrace?.invoke("release-screened")
            val cooperative = fence
            if (cooperative == null) {
                authorizeRelease(id, message)
                return
            }
            val sourceVisible = message.opt("sourceVisible") as? Boolean
            val cropProof = message.opt("cropProof") as? String
            if (sourceVisible == null || (expected?.method == "GET" && !sourceVisible) || cropProof == null ||
                !lease.recordPreAuditScreening(id, sourceVisible, cropProof)
            ) {
                lease.cancel()
                return
            }
            releaseStage = ReleaseStage.AUDITING
            cooperative.release().onUi { safe, failure ->
                if (canceled || port == null) return@onUi
                val allow = safe == true && failure == null
                if (allow) {
                    releaseStage = if (lease.needsReleaseConfirmation()) ReleaseStage.FINAL_SCREENING else ReleaseStage.COMPLETE
                }
                // Gecko still holds this request. A signed release grant can only follow its final proof.
                post(JSONObject().put("type", "network-release").put("requestId", id).put("allow", allow))
                if (!allow) lease.cancel()
            }
        }

        private fun authorizeRelease(id: String, message: JSONObject) {
            workerProofTrace?.invoke("release-final-screened")
            val sourceVisible = message.opt("sourceVisible") as? Boolean
            val cropProof = message.opt("cropProof") as? String
            if (expected?.method == "GET" && sourceVisible != true) {
                lease.cancel()
                return
            }
            if (lease.needsReleaseConfirmation()) {
                val grant = if (sourceVisible != null && cropProof != null) {
                    lease.authorizeScreenedRelease(id, sourceVisible, cropProof)
                } else null
                if (grant == null) {
                    lease.cancel()
                    return
                }
                releaseStage = ReleaseStage.COMPLETE
                post(JSONObject().put("type", "release-authorized").put("requestId", id).put("token", token)
                    .put("allow", true).put("expiresAtMs", grant.expiresAtMs).put("remainingMs", grant.remainingMs))
            } else if (sourceVisible != null && cropProof != null && lease.matchesPreviewCrop(cropProof) &&
                lease.recordReleaseSource(sourceVisible)
            ) releaseStage = ReleaseStage.COMPLETE
        }

        private fun receiveReceipt(sent: Boolean) {
            if (sent && !lease.releaseWasAuthorized()) return
            if (sent && releaseStage != ReleaseStage.COMPLETE) lease.recordReleaseSource(false)
            delivered.complete(sent)
        }

        fun disconnected(port: WebExtension.Port) {
            if (this.port !== port) return
            this.port = null
            if (retirement != null) finishRetirement(false)
            else if (!delivered.getNow(false)) lease.cancel()
            else closePort()
        }

        private fun authorizeRedirect(id: String, hop: Int, from: URI, to: URI) {
            redirectChecked.onUi { safe, failure ->
                if (canceled || port == null || lastHop != hop) return@onUi
                if (safe != true || failure != null || !runCatching { allowsUri(to) }.getOrDefault(false)) {
                    redirectDecision(id, hop, false)
                    return@onUi
                }
                try {
                    armRedirect(from, to).onUi { guard, error ->
                        if (guard != null && error == null && !canceled && port != null && lastHop == hop) {
                            redirect = Redirect(hop, guard)
                            redirectDecision(id, hop, true)
                        } else {
                            runCatching { guard?.cancel() }
                            redirectDecision(id, hop, false)
                        }
                    }
                } catch (_: RuntimeException) {
                    redirectDecision(id, hop, false)
                }
            }
        }

        private fun redirectDecision(id: String, hop: Int, allowed: Boolean) {
            post(JSONObject().put("type", "redirect-decision").put("requestId", id).put("hop", hop).put("allow", allowed))
        }

        private fun settleRedirect(read: Redirect, sent: Boolean) {
            read.checking = true
            val checked = CompletableFuture<Boolean>()
            redirectChecked = checked
            fun complete(passed: Boolean) {
                val current = redirect === read
                if (current) {
                    redirect = null
                    if (!passed) runCatching { read.guard.cancel() }
                }
                checked.complete(current && passed)
                retireTransport()
            }
            try {
                if (sent) read.guard.finish().onUi { safe, error -> complete(safe == true && error == null) }
                else complete(false)
            } catch (_: RuntimeException) {
                complete(false)
            }
        }

        override fun finish(): CompletionStage<Boolean> = originalChecked

        override fun cancel() {
            if (canceled) return
            canceled = true
            fence?.cancel()
            cancelRedirect()
            dispatched.complete(false)
            val id = requestId
            if (id != null && port != null && lease.pendingCancellationReceipt() != null) {
                retirement = scheduler.after(RETIRE_TIMEOUT_MS) { finishRetirement(false) }
                post(JSONObject().put("type", "retire").put("requestId", id))
            } else {
                finishRetirement(false)
            }
        }

        private fun finishRetirement(sent: Boolean) {
            retirement?.close()
            retirement = null
            closePort()
            try {
                if (sent) {
                    originalChecked.onUi { safe, error ->
                        if (safe != true || error != null) runCatching { network.cancel() }
                    }
                } else network.cancel()
            } finally {
                receiveReceipt(sent)
            }
        }

        private fun dispatch(): CompletionStage<Boolean> {
            if (canceled || port == null) dispatched.complete(false)
            else post(JSONObject().put("type", "dispatch"))
            return dispatched
        }

        private fun screenPreview(): CompletionStage<Boolean> {
            val id = requestId ?: return CompletableFuture.completedFuture(false)
            if (canceled || port == null || !lease.hasPendingPreview()) return CompletableFuture.completedFuture(false)
            val previous = previewCheck
            val timeout = StepRunner.APPROVAL_PREVIEW_TIMEOUT_MS
            val check = PreviewCheck(++previewSequence, scheduler.nowMillis() + timeout)
            previewCheck = check
            previous?.complete(false)
            if (previewCheck !== check) return check.result
            check.deadline = scheduler.after(timeout) {
                if (previewCheck === check) finishPreview(false)
            }
            post(JSONObject().put("type", "approval-refresh").put("requestId", id).put("check", check.id))
            return check.result
        }

        private fun finishPreview(safe: Boolean) {
            val check = previewCheck ?: return
            previewCheck = null
            check.complete(safe)
        }

        private fun closePort() {
            fence?.cancel()
            waiting.remove(token)
            val previous = port
            port = null
            previous?.requestPeerClose()
            finishPreview(false)
            if (redirect?.checking == false) cancelRedirect()
            retireTransport()
        }

        private fun cancelRedirect() {
            val read = redirect
            redirect = null
            runCatching { read?.guard?.cancel() }
        }

        private fun retireTransport() {
            if (port == null && redirect == null) lease.transportClosed.complete(Unit)
        }

        private fun <T> CompletionStage<T>.onUi(callback: (T?, Throwable?) -> Unit) {
            whenComplete { value, error -> scheduler.dispatch { callback(value, error) } }
        }

        private fun post(message: JSONObject) {
            try {
                port?.postMessage(message)
            } catch (_: RuntimeException) {
                // An already queued receipt can still arrive after the retire send fails.
                if (retirement != null) return
                if (delivered.getNow(false)) closePort() else lease.cancel()
            }
        }

        private fun fields(message: JSONObject, key: String): List<RequestField>? {
            val fields = message.optJSONArray(key) ?: return null
            if (fields.length() > 40) return null
            return (0 until fields.length()).map { index ->
                val pair = fields.optJSONArray(index) ?: return null
                if (pair.length() !in 3..4) return null
                val type = PreviewValueType.entries.firstOrNull { it.wireName == pair.opt(2) } ?: return null
                val credential = if (pair.length() == 4) pair.opt(3) as? Boolean ?: return null else false
                RequestField(pair.opt(0) as? String ?: return null, pair.opt(1) as? String ?: return null, type, credential)
            }
        }
    }

    private fun uri(text: String): URI? = runCatching { URI(text).takeIf(URI::isWebUri) }.getOrNull()
}
