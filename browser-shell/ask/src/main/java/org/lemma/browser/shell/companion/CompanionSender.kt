// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.json.JSONObject
import org.lemma.browser.agent.watch.FrozenCapture
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor

internal sealed interface SendResult {
    data object Live : SendResult
    data class HandOff(val turn: CompanionWire.Turn) : SendResult
}

internal class CompanionSender(
    private val transport: CompanionTransport,
    private val main: Executor,
    private val now: () -> Instant,
) {
    private data class Pending(
        val authority: CompanionSendAuthority,
        val page: CompanionTab,
        val question: String,
        val drafts: List<CaptureDraft>,
        val sentAt: Instant,
        val captures: List<UUID>,
        val id: UUID,
        val label: PageLabel,
    )

    private var retry: Pending? = null

    fun forget() { retry = null }

    fun send(
        page: CompanionTab,
        question: String,
        drafts: List<CaptureDraft>,
        attachment: CompanionAttachment?,
        pageLabel: PageLabel,
        stillAllowed: () -> Boolean,
    ): CompletionStage<SendResult> = send(page, question, drafts, attachment, pageLabel, null, stillAllowed)

    fun send(
        page: CompanionTab,
        question: String,
        drafts: List<CaptureDraft>,
        attachment: CompanionAttachment?,
        pageLabel: PageLabel,
        onDrawingSent: ((String, FrozenCapture) -> Unit)?,
        stillAllowed: () -> Boolean,
    ): CompletionStage<SendResult> {
        require(validQuestion(question) && drafts.size <= COMPANION_MAX_ATTACHMENTS)
        require(stillAllowed())
        val label = PageLabel(CompanionWire.safePage(pageLabel.url).orEmpty(), pageLabel.title.limitCharacters(300))
        return transport.sendAuthority(page.group, attachment).thenComposeAsync({ authority ->
            check(stillAllowed())
            check(authority.generation >= 0 && if (attachment == null) authority.attachmentVersion == null
                else authority.sessionId == attachment.sessionId && authority.attachmentVersion == attachment.version)
            val sentAt = now()
            val send = retry?.takeIf {
                it.authority == authority && it.page == page && it.question == question && it.label == label &&
                    it.drafts == drafts && sentAt < it.sentAt.plusSeconds(240)
            } ?: Pending(authority, page, question, drafts, sentAt, drafts.map { UUID.randomUUID() }, UUID.randomUUID(), label)
            retry = send
            // Build every payload before uploading any of them. A refused chip cannot cause a partial Send.
            val uploads = send.drafts.mapIndexed { index, draft ->
                CompanionWire.capture(authority, send.captures[index], draft, send.sentAt)
            }
            val finalRequest = if (attachment == null) {
                CompanionWire.turn(authority, send.id, send.question, send.captures, label, send.sentAt)
            } else CompanionWire.ownerMessage(send.question, send.captures)

            var chain: CompletionStage<String?> = CompletableFuture.completedFuture(null)
            for (request in uploads) {
                chain = chain.thenComposeAsync({ reply ->
                    check(reply == null && stillAllowed())
                    transport.signedUpload(request)
                }, main)
            }
            chain.thenComposeAsync({ reply ->
                check(reply == null && stillAllowed())
                if (attachment != null) {
                    transport.ownerMessage(authority.sessionId, send.id, finalRequest).thenApply { SendResult.Live }
                } else {
                    transport.signedUpload(finalRequest).thenApply { json ->
                        val turn = json?.let(::JSONObject)?.let(CompanionWire::readTurn)
                        check(turn != null && turn.state == "open" && turn.expiresAt > now() &&
                            turn.question == question && turn.label == label &&
                            turn.captureIds == send.captures.map(UUID::toString))
                        SendResult.HandOff(turn)
                    }
                }
            }, main).thenApplyAsync({ result ->
                if (retry === send) retry = null
                if (onDrawingSent != null) {
                    send.drafts.forEachIndexed { index, draft ->
                        draft.drawing?.let { selected ->
                            onDrawingSent(send.captures[index].toString(), selected.attachment.anchor(selected.expanded))
                        }
                    }
                }
                result
            }, main)
        }, main)
    }
}
