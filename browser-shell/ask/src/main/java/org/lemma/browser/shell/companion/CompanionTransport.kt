// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletionStage

data class CompanionAttachOffer(val code: String, val expiresAt: Instant)

/** Authority for exactly one OS-L46 device-signed Send. */
data class CompanionSendAuthority(
    val ownerId: UUID,
    val sessionId: UUID,
    val deviceId: UUID,
    val generation: Long,
    val attachmentVersion: Long?,
)

sealed interface CompanionEvent {
    val group: String

    data class Attachment(
        override val group: String,
        val state: CompanionAttachment?,
        val ended: CompanionAttachment? = null,
    ) : CompanionEvent

    /** The host supplies an audited browser-view-step (say) for this session or turn. */
    data class Say(
        override val group: String,
        val sessionId: UUID?,
        val turnCode: String?,
        val stepJson: String,
    ) : CompanionEvent

    /** One audited OS-L46 step from the relay, bound to the owner tab and confirmed attach generation. */
    data class ViewStep(
        override val group: String,
        val tabId: String,
        val sessionId: UUID,
        val attachmentVersion: Long,
        val stepJson: String,
        val result: (String) -> Unit,
    ) : CompanionEvent
}

/**
 * The host owns attachment, Stop, signing and authenticated relay delivery. This contract is used
 * by the Companion in the canary and by device fixtures. Observation replays the currently
 * confirmed attachment state. It never implies that generating a code attached a chat.
 */
interface CompanionTransport {
    fun observe(receive: (CompanionEvent) -> Unit): AutoCloseable
    fun offerAttachCode(group: String): CompletionStage<CompanionAttachOffer>
    fun stop(group: String, attachment: CompanionAttachment)
    /** Suspend owner-visible relay effects while the browser is backgrounded, bubbled or locked. */
    fun ownerVisibility(visible: Boolean)

    /** Resolve the current device context on Send. A null attachment requests a Hand-off context. */
    fun sendAuthority(group: String, attachment: CompanionAttachment?): CompletionStage<CompanionSendAuthority>

    /**
     * Sign the exact UTF-8 request in the lemma.cobrowse-upload.v2 domain and submit it.
     * A committed capture returns null (HTTP 204). A committed turn returns its JSON (HTTP 200).
     * All other results complete exceptionally.
     */
    fun signedUpload(requestJson: String): CompletionStage<String?>

    /** Append one owner_message. Deduplicate local retries with eventId. */
    fun ownerMessage(sessionId: UUID, eventId: UUID, eventJson: String): CompletionStage<Unit>
}
