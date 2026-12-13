// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor

internal sealed interface SendResult {
    data object Live : SendResult
    data class HandOff(val turn: CompanionWire.Turn) : SendResult
}

/** Exact element IDs committed in an owner message after the per-capture wire budget is applied. */
internal data class SentCapture(val draft: CaptureDraft, val id: String, val elementIds: List<String>)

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
        val tabs: List<CompanionTurnTab>?,
        val answerTo: String?,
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
        onCapturesSent: ((List<SentCapture>) -> Unit)?,
        stillAllowed: () -> Boolean,
    ): CompletionStage<SendResult> = send(page, question, drafts, attachment, pageLabel, onCapturesSent, null, stillAllowed)

    fun send(
        page: CompanionTab,
        question: String,
        drafts: List<CaptureDraft>,
        attachment: CompanionAttachment?,
        pageLabel: PageLabel,
        onCapturesSent: ((List<SentCapture>) -> Unit)?,
        tabs: List<CompanionTurnTab>?,
        stillAllowed: () -> Boolean,
    ): CompletionStage<SendResult> = sendInternal(page, question, drafts, attachment, pageLabel,
        onCapturesSent, tabs, null, stillAllowed)

    /** A reply is never a hand-off or a capture; expiry is checked before authorization and before append. */
    fun answer(
        page: CompanionTab, ask: CompanionAsk, reply: String, attachment: CompanionAttachment,
        tabs: List<CompanionTurnTab>, stillAllowed: () -> Boolean,
    ): CompletionStage<SendResult> {
        fun allowed() = ask.accepts(reply, now()) && stillAllowed()
        return try {
            check(allowed()) { "Question unavailable" }
            sendInternal(page, reply, emptyList(), attachment, PageLabel(page.address, page.title),
                null, tabs, ask.id, ::allowed)
        } catch (failure: Exception) {
            CompletableFuture<SendResult>().apply { completeExceptionally(failure) }
        }
    }

    private fun sendInternal(
        page: CompanionTab,
        question: String,
        drafts: List<CaptureDraft>,
        attachment: CompanionAttachment?,
        pageLabel: PageLabel,
        onCapturesSent: ((List<SentCapture>) -> Unit)?,
        tabs: List<CompanionTurnTab>?,
        answerTo: String?,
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
                    it.drafts == drafts && it.tabs == tabs && it.answerTo == answerTo && sentAt < it.sentAt.plusSeconds(240)
            } ?: Pending(authority, page, question, drafts, sentAt, drafts.map { UUID.randomUUID() }, UUID.randomUUID(), label, tabs?.toList(), answerTo)
            retry = send
            // Build every payload before uploading any of them. A refused chip cannot cause a partial Send.
            val uploads = send.drafts.mapIndexed { index, draft ->
                CompanionWire.prepareCapture(authority, send.captures[index], draft, send.sentAt)
            }
            val finalRequest = if (attachment == null) {
                CompanionWire.turn(authority, send.id, send.question, send.captures, label, send.sentAt, send.tabs)
            } else CompanionWire.ownerMessage(send.question, send.captures, send.tabs, send.answerTo)

            var chain: CompletionStage<String?> = CompletableFuture.completedFuture(null)
            for (capture in uploads) {
                chain = chain.thenComposeAsync({ reply ->
                    check(reply == null && stillAllowed())
                    transport.signedUpload(capture.request)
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
                onCapturesSent?.invoke(send.drafts.mapIndexed { index, draft ->
                    SentCapture(draft, send.captures[index].toString(), uploads[index].elementIds)
                })
                result
            }, main)
        }, main)
    }
}
