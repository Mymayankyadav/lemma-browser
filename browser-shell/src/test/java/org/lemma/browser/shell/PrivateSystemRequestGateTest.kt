// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateSystemRequestGateTest {
    @Test fun privateIconRepliesAreRetiredOnLockAndCannotReplaceTheNextUnlockedDocument() {
        val requests = TabIconEpoch()
        val beforeLock = requests.next()
        requests.cancel()
        assertFalse(requests.accepts(beforeLock))
        val afterUnlock = requests.next()
        assertFalse(requests.accepts(beforeLock))
        assertTrue(requests.accepts(afterUnlock))
        requests.cancel()
        assertFalse(requests.accepts(afterUnlock))
    }
    @Test fun returningFocusWhileLockedDoesNotGrantAndVerifiedSameOwnerGetsOneResult() {
        val owner = Any()
        val delivered = mutableListOf<Pair<Boolean, String?>>()
        val gate = PrivateSystemRequestGate<Any, String>(owner) { ok, value -> delivered.add(ok to value) }
        gate.receive(true, "staged-file")
        gate.release(owner, canPresent = false)
        gate.release(Any(), canPresent = true)
        assertTrue(gate.retainsOwner)
        assertTrue(delivered.isEmpty())
        gate.release(owner, canPresent = true)
        gate.release(owner, canPresent = true)
        assertFalse(gate.retainsOwner)
        assertEquals(listOf(true to "staged-file"), delivered)
    }

    @Test fun relockingBeforeTheLegacyCallbackRevokesThePendingGrant() {
        val owner = Any()
        var ownerPending = true
        var grants = 0
        val handler = mutableListOf<() -> Unit>()
        val gate = PrivateSystemRequestGate<Any, String>(owner) { accepted, _ ->
            handler.add { if (accepted && ownerPending) grants++ }
        }
        gate.receive(true, "permission")
        gate.release(owner, canPresent = true)
        // The view preserves only a retained owner when detaching for the next lock.
        if (!gate.retainsOwner) ownerPending = false
        handler.forEach { it() }
        assertEquals(0, grants)
    }

    @Test fun navigationCancellationCleansBothHeldAndLateStagedFiles() {
        val cleaned = mutableListOf<String>()
        fun request() = PrivateSystemRequestGate<Any, String>(Any()) { accepted, path ->
            assertFalse(accepted)
            path?.let(cleaned::add)
        }
        request().apply { receive(true, "held"); cancel(); cancel() }
        request().apply { cancel(); receive(true, "late") }
        assertEquals(listOf("held", "late"), cleaned)
    }
}
