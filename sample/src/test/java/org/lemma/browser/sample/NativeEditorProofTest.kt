// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.NativeEditorProof

class NativeEditorProofTest {
    @Test fun aMatchingReplyIsAcceptedOnlyOnce() {
        for (replyTicket in listOf<Number>(7, 7L, 7.0)) {
            val proof = NativeEditorProof(7, 11L)

            assertTrue(proof.consume(replyTicket, proof.nonce, 11L))
            assertFalse(proof.consume(replyTicket, proof.nonce, 11L))
        }
    }

    @Test fun anEarlierChallengeCannotAuthorizeANewStepOnTheSameTicket() {
        val previous = NativeEditorProof(7, 11L, "11111111-1111-4111-8111-111111111111")
        val current = NativeEditorProof(7, 11L, "22222222-2222-4222-8222-222222222222")

        assertFalse(current.consume(7, previous.nonce, 11L))
        assertFalse(current.consume(7, current.nonce, 11L))
    }

    @Test fun aDocumentChangeInvalidatesAnOtherwiseMatchingReply() {
        val proof = NativeEditorProof(7, 11L)

        assertFalse(proof.consume(7, proof.nonce, 12L))
        assertFalse(proof.consume(7, proof.nonce, 11L))
    }

    @Test fun aMissingOrMalformedReplyConsumesItsChallenge() {
        val nonce = "11111111-1111-4111-8111-111111111111"
        val invalidReplies = listOf<Pair<Any?, Any?>>(
            null to nonce,
            "7" to nonce,
            7.5 to nonce,
            8 to nonce,
            7 to null,
            7 to StringBuilder(nonce),
            7 to "",
        )

        for ((replyTicket, replyNonce) in invalidReplies) {
            val proof = NativeEditorProof(7, 11L, nonce)
            assertFalse(
                "Accepted invalid reply ($replyTicket, $replyNonce)",
                proof.consume(replyTicket, replyNonce, 11L),
            )
            assertFalse("A rejected challenge could be retried", proof.consume(7, nonce, 11L))
        }
    }
}
