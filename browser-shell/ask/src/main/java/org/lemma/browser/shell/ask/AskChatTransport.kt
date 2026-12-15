// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

data class OwnerMessagePayload(val text: String)

/** Pending `life_browser_events` row. The phone assigns the sequence and timestamp. */
data class AskOwnerMessage(val sessionId: String, val payload: OwnerMessagePayload) {
    val kind: String get() = "owner_message"
}

/** References supplied alongside a `say` step can point to a page or identify a memory. */
data class AskSource(val label: String, val address: String? = null)

data class AskSayAnswer @JvmOverloads constructor(
    val say: String,
    val sources: List<AskSource> = emptyList(),
    val title: String? = null,
    val page: String? = null,
    val provider: String? = null,
    val question: String? = null,
)

/** The phone implements this for one already-attached, owner-visible Watch or Drive chat. */
interface AskChatTransport {
    val sessionId: String

    fun sendOwnerMessage(event: AskOwnerMessage, complete: (Boolean) -> Unit)

    /** Deliver validated `say` steps for this session. The receiver can be called on any thread. */
    fun observeSay(receive: (AskSayAnswer) -> Unit): AutoCloseable
}

internal fun ownerMessage(sessionId: String, input: AddressBarInput): AskOwnerMessage? {
    val question = (input as? AddressBarInput.Ask)?.takeUnless(AddressBarInput.Ask::companion)?.question ?: return null
    if (sessionId.isBlank() || question.isBlank() || question.length > 2000) return null
    return AskOwnerMessage(sessionId, OwnerMessagePayload(question))
}
