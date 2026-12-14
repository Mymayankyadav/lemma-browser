// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchAuditEvent
import org.lemma.browser.shell.companion.CompanionAttachOffer
import org.lemma.browser.shell.companion.CompanionAttachment
import org.lemma.browser.shell.companion.CompanionEvent
import org.lemma.browser.shell.companion.CompanionProtectedSurfaces
import org.lemma.browser.shell.companion.CompanionSendAuthority
import org.lemma.browser.shell.companion.CompanionTransport
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** The sample has no remote relay. This transport records the exact wire and simulates audited delivery. */
internal class SampleCompanion : CompanionTransport {
    val uploads = linkedMapOf<String, JSONObject>()
    val captureRequests = mutableListOf<String>()
    val messages = linkedMapOf<UUID, JSONObject>()
    val stopped = mutableListOf<CompanionAttachment>()
    val watchAudit = mutableListOf<WatchAuditEvent>()
    var protectedSurfaces = CompanionProtectedSurfaces()
    var authorizations = 0
        private set
    val prompts = mutableListOf<String>()
    val prompt: String? get() = prompts.lastOrNull()
    var chatAvailable = true
    var uploadFailureAt: Int? = null
    /** B45: the relay cannot sign a Send (no Core identity or enrolled device), as the Canary's host did on 13 Dec 2026. */
    var sendAuthorityFails = false
    private var receiver: ((CompanionEvent) -> Unit)? = null
    private var attachment: CompanionAttachment? = null
    private var generation = 0L
    private val turnCodes = linkedMapOf<String, String>()
    var ownerVisible = false
        private set

    override fun observe(receive: (CompanionEvent) -> Unit): AutoCloseable {
        receiver = receive
        return AutoCloseable { receiver = null }
    }

    override fun offerAttachCode(group: String) =
        CompletableFuture.completedFuture(CompanionAttachOffer("K7Q-2PX", Instant.now().plusSeconds(900)))

    @JvmOverloads
    fun confirm(group: String = "ungrouped", seconds: Long = 720, mode: ViewSessionMode = ViewSessionMode.LIVE): CompanionAttachment {
        val attached = CompanionAttachment(SESSION, ++generation, Instant.now().plusSeconds(seconds), mode)
        attachment = attached
        receiver?.invoke(CompanionEvent.Attachment(group, attached))
        return attached
    }

    fun viewStep(
        step: JSONObject, bound: CompanionAttachment, tabId: String, group: String = "ungrouped",
    ): CompletableFuture<String> {
        val reply = CompletableFuture<String>()
        val receive = receiver ?: return CompletableFuture.completedFuture("refused:denied")
        receive(CompanionEvent.ViewStep(group, tabId, bound.sessionId, bound.version, step.toString()) { reply.complete(it) })
        return reply
    }

    override fun stop(group: String, attachment: CompanionAttachment) {
        stopped.add(attachment)
        if (this.attachment == attachment) this.attachment = null
        receiver?.invoke(CompanionEvent.Attachment(group, null, ended = attachment))
    }

    override fun ownerVisibility(visible: Boolean) { ownerVisible = visible }

    override fun sendAuthority(group: String, attachment: CompanionAttachment?): CompletableFuture<CompanionSendAuthority> {
        authorizations++
        if (sendAuthorityFails) return CompletableFuture<CompanionSendAuthority>().apply {
            completeExceptionally(IllegalStateException("fixture: no Core identity"))
        }
        return CompletableFuture.completedFuture(CompanionSendAuthority(OWNER, SESSION, DEVICE, generation, attachment?.version))
    }

    override fun signedUpload(requestJson: String): CompletableFuture<String?> {
        captureRequests.add(requestJson)
        val request = JSONObject(requestJson)
        if (captureRequests.size == uploadFailureAt) return CompletableFuture<String?>().apply {
            completeExceptionally(IllegalStateException("fixture failure"))
        }
        if (request.getString("kind") == "capture") {
            val capture = request.getJSONObject("capture")
            uploads[capture.getString("capture_id")] = capture
            return CompletableFuture.completedFuture(null)
        }
        val turn = request.getJSONObject("turn")
        val code = turnCodes.getOrPut(turn.getString("turn_id")) {
            "QX7-" + ("K2P".toInt(36) + turnCodes.size).toString(36).uppercase(Locale.ROOT)
        }
        val reply = JSONObject().put("code", code).put("question", turn.getString("question"))
            .put("capture_ids", turn.getJSONArray("capture_ids")).put("url", turn.getString("url"))
            .put("title", turn.getString("title")).put("state", "open")
            .put("expires_at", Instant.now().plusSeconds(900).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
        return CompletableFuture.completedFuture(reply.toString())
    }

    override fun ownerMessage(sessionId: UUID, eventId: UUID, eventJson: String): CompletableFuture<Unit> {
        check(ownerVisible && sessionId == SESSION && attachment?.expiresAt?.let { it > Instant.now() } == true)
        messages[eventId] = JSONObject(eventJson)
        return CompletableFuture.completedFuture(Unit)
    }

    fun say(text: String, group: String = "ungrouped", turnCode: String? = null, reference: String? = null, quote: String? = null) {
        val step = JSONObject().put("kind", "say").put("text", text)
        reference?.let {
            val ref = JSONObject().put("n", 1).put("element_id", it)
            quote?.let { ref.put("quote", it) }
            step.put("refs", JSONArray().put(ref))
        }
        receiver?.invoke(CompanionEvent.Say(group, if (turnCode == null) SESSION else null, turnCode, step.toString()))
    }

    fun openChat(value: String): Boolean {
        prompts.add(value)
        return chatAvailable
    }

    companion object {
        const val HANDOFF = "QX7-K2P"
        private val OWNER = UUID.fromString("53d691e3-de5c-48d5-9b01-c0ecaeb189ad")
        private val SESSION = UUID.fromString("7a9ea152-5f94-4351-a50d-bd83a5430471")
        private val DEVICE = UUID.fromString("72051b5e-5095-4ae3-a60d-21ebb68d0427")
    }
}
