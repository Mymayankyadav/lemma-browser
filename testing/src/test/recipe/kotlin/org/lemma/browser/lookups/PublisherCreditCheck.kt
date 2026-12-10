// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI

/** The Chromium fixture supplies the shipped publisher reader's output for this one verified page. */
object PublisherCreditCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val publisher = URI(args[0])
        val evidence = PublisherEvidence(
            url = publisher, title = null, captions = emptyList(), showsSelectedImage = args[1] == args[2],
            original = URI(args[3]), creditsOriginal = args[4].toBooleanStrict(), creator = args[5], licence = args[6],
        )
        val report = ProvenanceEvidence.report(null, emptyList(), listOf(evidence), null, emptySet())
        check(report.original == null) { "The linked original was never read" }
        check(report.creatorCredit == ProvenanceQuote("Fixture photographer", publisher)) {
            "Missing publisher's photographer credit or its source URL"
        }
        check(report.licenceCredit == ProvenanceQuote("CC BY", publisher)) {
            "Missing publisher's licence or its source URL"
        }
        check(report.source == publisher)
    }
}
