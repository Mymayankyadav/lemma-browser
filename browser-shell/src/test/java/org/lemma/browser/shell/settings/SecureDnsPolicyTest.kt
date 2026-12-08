// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SecureDnsPolicyTest {
    @Test fun automaticLeavesModeZeroForGeckosProviderAndNetworkHeuristics() {
        assertEquals(5, SecureDnsMode.Off.engineResolverMode())
        assertEquals(0, SecureDnsMode.Automatic.engineResolverMode())
        assertEquals(3, checkNotNull(SecureDnsMode.Provider.parse("https://dns.fixture.example/dns-query")).engineResolverMode())
    }
}
