// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.util.UUID

/** One native challenge for one editor on one live page-map connection. */
class NativeEditorProof(
    private val ticket: Int,
    private val documentEpoch: Long,
    val nonce: String = UUID.randomUUID().toString(),
) {
    private var consumed = false

    init {
        require(ticket > 0)
        require(nonce.isNotEmpty())
    }

    /** A refused or malformed reply also consumes the challenge; no reply can be replayed. */
    @Synchronized
    fun consume(replyTicket: Any?, replyNonce: Any?, currentEpoch: Long): Boolean {
        if (consumed) return false
        consumed = true
        return currentEpoch == documentEpoch && replyTicket is Number &&
            replyTicket.toDouble() == ticket.toDouble() && replyNonce is String && replyNonce == nonce
    }
}
