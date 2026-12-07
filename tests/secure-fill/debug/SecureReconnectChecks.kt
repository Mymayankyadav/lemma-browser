// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

/** Runs in the core debug module, where the recovery proof is internal. */
object SecureReconnectChecks {
    fun authenticateOnlyTheReplacementOfTheOriginalDocument() {
        val original = Any()
        val replacement = Any()
        val unrelated = Any()
        val document = "a1111111-b222-4333-a444-b55555555555"
        val differentDocument = "c1111111-b222-4333-a444-b55555555555"
        val proof = SecureReconnectProof(original, document)

        check(!proof.authenticates(null, replacement, document))
        check(!proof.authenticates(original, original, document))
        check(!proof.authenticates(replacement, unrelated, document))
        check(!proof.authenticates(replacement, replacement, differentDocument))
        check(proof.authenticates(replacement, replacement, document))
        check(!proof.identifiesDocument(differentDocument))
        check(proof.identifiesDocument(document))
    }
}
