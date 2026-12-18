// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B51BridgeTest {
    private val uid = 10001
    private val tab = PrivateCompanionTab("fixture-tab", 3)
    private fun message(transient: Boolean = true) =
        PrivateCompanionEvent(PrivateCompanionEventKind.MESSAGE, "synthetic question", transient)

    @Test fun otherUidCannotAppendOrRead() {
        val lease = PrivateCompanionLease(uid, tab)
        assertFalse(lease.append(uid + 1, tab, message()))
        assertNull(lease.snapshot(uid + 1, tab))
        assertTrue(lease.snapshot(uid, tab)!!.isEmpty())
        assertTrue(lease.append(uid, tab, message()))
        assertEquals("synthetic question", lease.snapshot(uid, tab)!!.single().text)
    }

    @Test fun staleVersionWrongTabAndNonTransientEventsAreRefused() {
        val lease = PrivateCompanionLease(uid, tab)
        assertFalse(lease.append(uid, tab.copy(version = 2), message()))
        assertFalse(lease.append(uid, tab.copy(version = 4), message()))
        assertFalse(lease.append(uid, tab.copy(ref = "other-tab"), message()))
        assertFalse(lease.append(uid, tab, message(transient = false)))
        assertTrue(lease.snapshot(uid, tab)!!.isEmpty())
        assertTrue(lease.append(uid, tab, message()))
    }

    @Test fun visibilityWithdrawalClosesTheActualBindingAndUnlockCreatesANewOne() {
        val binding = PrivateCompanionBinding<AutoCloseable>()
        val closed = mutableListOf<PrivateCompanionTab>()
        val opened = mutableListOf<PrivateCompanionTab>()
        val connect: (PrivateCompanionTab) -> AutoCloseable = { selected ->
            opened.add(selected)
            AutoCloseable { closed.add(selected) }
        }
        binding.select(tab, connect)
        binding.select(tab, connect)
        assertEquals(listOf(tab), opened)
        binding.select(null, connect)
        assertEquals(listOf(tab), closed)
        assertNull(binding.current)
        binding.select(tab, connect)
        binding.select(tab.copy(version = 4), connect)
        assertEquals(listOf(tab, tab, tab.copy(version = 4)), opened)
        assertEquals(listOf(tab, tab), closed)
        binding.clear()
        assertEquals(opened, closed)
    }

    @Test fun revokedLeaseCannotReadSendOrRestoreAfterUnlock() {
        val beforeLock = PrivateCompanionLease(uid, tab)
        assertTrue(beforeLock.append(uid, tab, message()))
        beforeLock.revoke()
        beforeLock.revoke()
        assertFalse(beforeLock.append(uid, tab, message()))
        assertNull(beforeLock.snapshot(uid, tab))
        val afterUnlock = PrivateCompanionLease(uid, tab)
        assertTrue(afterUnlock.snapshot(uid, tab)!!.isEmpty())
        assertTrue(afterUnlock.append(uid, tab, message()))
        assertNull(beforeLock.snapshot(uid, tab))
    }

    @Test fun onlyOneExactAttemptCanOpenDuringTheCurrentUiTransaction() {
        val approval = PrivateCompanionAdmission<Any>()
        val pid = 45
        val token = Any()
        assertFalse(approval.consume(pid, tab, token))
        val result = approval.duringOpen(pid, tab, token) {
            assertNull(approval.duringOpen(pid, tab, Any()) { true })
            assertFalse(approval.consume(pid + 1, tab, token))
            assertFalse(approval.consume(pid, tab.copy(version = 2), token))
            assertFalse(approval.consume(pid, tab.copy(version = 4), token))
            assertFalse(approval.consume(pid, tab.copy(ref = "another"), token))
            assertFalse(approval.consume(pid, tab, Any()))
            assertTrue(approval.consume(pid, tab, token))
            assertFalse(approval.consume(pid, tab, token))
            true
        }
        assertEquals(true, result)
        assertFalse(approval.consume(pid, tab, token))
        assertFalse(approval.consume(pid, tab.copy(version = 2), Any()))
    }

    @Test fun evenAnAbandonedOpenExpiresAndTheSameVersionNeedsFreshApproval() {
        val approval = PrivateCompanionAdmission<Any>()
        val old = Any()
        val fresh = Any()
        val pid = 45
        assertNull(approval.duringOpen<Any>(pid, tab, old) { null })
        assertFalse(approval.consume(pid, tab, old))
        val rejected = runCatching { approval.duringOpen<Unit>(pid, tab, old) { error("no relay") } }
        assertTrue(rejected.isFailure)
        assertFalse(approval.consume(pid, tab, old))
        assertEquals(true, approval.duringOpen(pid, tab, fresh) {
            assertFalse(approval.consume(pid, tab, old))
            approval.consume(pid, tab, fresh)
        })
        assertFalse(approval.consume(pid, tab, fresh))
    }
}
