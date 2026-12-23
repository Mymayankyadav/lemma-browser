// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import javax.security.auth.x500.X500Principal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CertificateFactsTest {
    @Test fun subjectComesFromTheFailedRequestAndNeverFromTheRequestedSite() {
        assertEquals("presented.example", CertificateFacts.name(X500Principal("CN=presented.example,O=Company")))
        assertNull(CertificateFacts.name(X500Principal("")))
        assertNull(CertificateFacts.from(null))
        assertEquals("bad.example", CertificateFacts.name(X500Principal("CN=bad\u202e.example")))
    }

    @Test fun noExpiryClaimIfTheDateIsMissingOrWithinTheGivenPeriod() {
        val facts = CertificateFacts("presented.example", "Example CA", 10L, 30L)
        assertEquals(CertificateFacts.Timing.FUTURE, facts.timing(9))
        assertEquals(CertificateFacts.Timing.UNKNOWN, facts.timing(10))
        assertEquals(CertificateFacts.Timing.UNKNOWN, facts.timing(30))
        assertEquals(CertificateFacts.Timing.EXPIRED, facts.timing(31))
        assertEquals(CertificateFacts.Timing.UNKNOWN, facts.copy(until = null).timing(31))
    }

    @Test fun onlyBackOrRetryIsOfferedToEitherProfileEvenWhenThereAreNoDetails() {
        val failure = BrowserFailure(BrowserError.CERTIFICATE, "https://requested.example")
        for (personal in listOf(false, true)) {
            for (facts in listOf(null, CertificateFacts("other.example", null, null, 3))) {
                val page = failure.copy(certificate = facts).lineError(personal)
                assertEquals(LineRecovery.BACK, page.first)
                assertEquals(LineRecovery.RETRY, page.second)
            }
        }
    }
}
