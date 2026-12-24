// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineRecoveryTest {
    private val url = "https://reading.invalid/lesson"
    private val offline = BrowserFailure(BrowserError.OFFLINE, url)
    private val policy = OfflineRecovery()

    @Test fun onlyTheVisiblePageConsumesAValidatedTransitionAndOnlyOnce() {
        policy.failed(offline, false)
        assertNull(policy.consume(offline, false, true))
        assertNull(policy.consume(offline, null, true))
        assertNull(policy.consume(offline, true, false))
        assertEquals(url, policy.consume(offline, true, true))
        assertNull(policy.consume(offline, true, true))
    }

    @Test fun initialOnlineCallbackAndFailedRetryDoNotFormALoop() {
        policy.failed(offline, true)
        assertNull(policy.consume(offline, true, true))
        assertNull(policy.consume(offline, false, false))
        assertEquals(url, policy.consume(offline, true, true))
        policy.failed(offline, true)
        assertNull(policy.consume(offline, true, true))
    }

    @Test fun changingTheDocumentOrFaultInvalidatesTheWait() {
        for (next in listOf(null, offline.copy(), offline.copy(type = BrowserError.CERTIFICATE))) {
            policy.failed(offline, false)
            assertNull(policy.consume(next, true, true))
            assertNull(policy.consume(offline, true, true))
        }
    }

    @Test fun networkValidationCannotRetryAnotherFailure() {
        for (type in BrowserError.entries.filter { it != BrowserError.OFFLINE }) {
            val failure = BrowserFailure(type, url)
            policy.failed(failure, false)
            assertNull(policy.consume(failure, true, true))
        }
    }
}
