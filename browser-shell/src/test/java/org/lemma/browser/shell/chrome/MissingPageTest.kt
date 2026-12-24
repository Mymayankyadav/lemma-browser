// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MissingPageTest {
    private val address = "https://docs.example:443/article%20A?secret=private#part"

    @Test fun onlyAPublicPersonalOriginAndPathCanReachTheArchive() {
        assertEquals("https://web.archive.org/web/2/https://docs.example/article%20A", archiveAddress(address, true))
        assertNull(archiveAddress(address, false))
        assertEquals("https://docs.example:443/", siteFront(address))
        for (host in listOf("localhost", "192.168.0.1", "[::1]", "phone.local", "dev.internal", "server:8081",
                "me:password@secret.example", "vpn.home.arpa", "computer.lan", "private.onion")) {
            assertNull(archiveAddress("https://$host/page", true))
        }
    }

    @Test fun verifiedMissingPageOffersOnlyUserActionsAndKeepsPrivateLocal() {
        val missing = BrowserFailure(BrowserError.NETWORK, address, missing = true)
        assertEquals(LineRecovery.ARCHIVE, missing.lineError(true).first)
        assertEquals(LineRecovery.FRONT, missing.lineError(true).second)
        assertEquals(LineRecovery.FRONT, missing.lineError(false).first)
        assertEquals(LineRecovery.BACK, missing.lineError(false).second)
        assertEquals(LineRecovery.RETRY, missing.copy(missing = false).lineError(true).first)
    }
}
