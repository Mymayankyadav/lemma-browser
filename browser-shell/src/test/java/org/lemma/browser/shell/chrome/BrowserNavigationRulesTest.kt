// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserNavigationRulesTest {
    @Test fun denialRetainsTheHostsTechnicalReasonAndNoRuleDoesNotOverrideOtherDelegates() {
        val address = "https://blocked.fixture.invalid/"
        val rule = BrowserNavigationRules { requested ->
            assertEquals(address, requested)
            "site-rule fixture-block: navigate denied"
        }
        assertEquals("site-rule fixture-block: navigate denied", navigationDenial(rule, address, "unavailable"))
        assertNull(navigationDenial(null, address, "unavailable"))
        assertNull(navigationDenial(BrowserNavigationRules { null }, address, "unavailable"))
    }

    @Test fun failedOrBlankDenialsRemainDeniedWithATechnicalReason() {
        val failed = BrowserNavigationRules { throw IllegalStateException("unavailable fixture policy") }
        assertEquals("policy unavailable", navigationDenial(failed, "https://fixture.invalid/", "policy unavailable"))
        assertEquals("policy unavailable", navigationDenial(BrowserNavigationRules { " " },
            "https://fixture.invalid/", "policy unavailable"))
    }
}
