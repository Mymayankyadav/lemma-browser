// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LineErrorTest {
    @Test fun knownNameIsAnOriginOnlyAndMustMatchASingleTypo() {
        val names = listOf("http://sample.example/", "https://has@sample.example/",
            "https://sample.example:444/", "https://sample.example/other?search=term")
        for (typed in listOf("sampe", "samplle", "sapmle", "sampla")) {
            assertEquals("sample.example", nearbyHost("https://$typed.example/", names))
        }
        assertNull(nearbyHost("https://sampe.example/", names.take(3)))
        assertNull(nearbyHost("https://sample.example/", names))
        assertNull(nearbyHost("https://sample.exampl/", names))
        assertNull(nearbyHost("https://unknown.example/", names))
    }

    @Test fun privateFaultsDoNotOfferHistoryOrSavedPages() {
        val dns = BrowserFailure(BrowserError.DNS, "https://sampe.example/", nearby = "sample.example")
        assertEquals(LineRecovery.VISIT, dns.lineError(true).first)
        assertEquals(LineRecovery.EDIT, dns.lineError(false).first)
        val offline = BrowserFailure(BrowserError.OFFLINE, null)
        assertEquals(LineRecovery.SAVED, offline.lineError(true).second)
        assertNull(offline.lineError(false).second)
    }

    @Test fun blockedPagesOnlyReturnAndCertificateRetriesUseNavigation() {
        for (personal in listOf(false, true)) {
            val blocked = BrowserFailure(BrowserError.RULE, null).lineError(personal)
            assertEquals(LineRecovery.BACK, blocked.first)
            assertNull(blocked.second)
            val warning = BrowserFailure(BrowserError.SAFE_BROWSING, null).lineError(personal)
            assertEquals(LineRecovery.RETURN, warning.first)
            assertNull(warning.second)
            val tls = BrowserFailure(BrowserError.CERTIFICATE, null).lineError(personal)
            assertEquals(LineRecovery.BACK, tls.first)
            assertEquals(LineRecovery.RETRY, tls.second)
        }
    }
}
