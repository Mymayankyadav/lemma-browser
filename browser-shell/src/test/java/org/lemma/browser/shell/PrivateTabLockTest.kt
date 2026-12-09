// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateTabLockTest {
    private val auth = FakeAuthenticator()
    private val lock = PrivateTabLock(auth) {}

    @Test fun returningLocksPrivateTabsAndWithholdsThumbnails() {
        enter()
        assertFalse(lock.isLocked)
        assertTrue(lock.canRenderThumbnails)

        lock.leave(lockOnLeave = true)
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)

        enter()
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)
        lock.unlock()
        assertTrue(lock.isAuthenticating)
        assertFalse(lock.canRenderThumbnails)
        auth.answer(success = true)

        assertFalse(lock.isLocked)
        assertFalse(lock.isAuthenticating)
        assertTrue(lock.canRenderThumbnails)
    }

    @Test fun failureOrCancellationLeavesTabsLockedAndAllowsRetry() {
        leaveAndReturn()
        lock.unlock()
        auth.answer(success = false)
        assertTrue(lock.isLocked)
        assertTrue(lock.authenticationFailed)
        assertFalse(lock.isAuthenticating)
        assertFalse(lock.canRenderThumbnails)

        lock.unlock()
        assertEquals(2, auth.requests.size)
        auth.answer(success = true)
        assertFalse(lock.isLocked)
        assertTrue(lock.canRenderThumbnails)
    }

    @Test fun lateSuccessCannotUnlockAfterLeavingOrReplaceANewerAttempt() {
        leaveAndReturn()
        lock.unlock()
        lock.leave(lockOnLeave = true)
        assertEquals(1, auth.cancellations)

        auth.answer(success = true, attempt = 0)
        enter()
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)

        lock.unlock()
        auth.answer(success = true, attempt = 0)
        assertTrue(lock.isAuthenticating)
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)
        auth.answer(success = true, attempt = 1)
        assertFalse(lock.isLocked)
    }

    @Test fun verifiedCallbackCannotRevealTabsWithoutWindowFocus() {
        leaveAndReturn()
        lock.unlock()
        lock.setForeground(false)
        auth.answer(success = true)
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)

        lock.leave(lockOnLeave = true)
        enter()
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)
    }

    @Test fun expectedCredentialHandoffKeepsTheWindowCoveredUntilItReturns() {
        leaveAndReturn()
        lock.unlock()
        lock.leave(lockOnLeave = true, credentialHandoff = true)
        assertEquals(0, auth.cancellations)
        assertFalse(lock.canRenderThumbnails)

        lock.enter(lockOnLeave = true)
        auth.answer(success = true)
        assertTrue(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)
        lock.setForeground(true)
        assertTrue(lock.canRenderThumbnails)
    }

    @Test fun changingPreferenceWhileAwayAppliesOnReturnWithoutRevealingAlreadyLockedTabs() {
        enter(enabled = false)
        lock.leave(lockOnLeave = false)
        assertFalse(lock.isLocked)
        assertFalse(lock.canRenderThumbnails)
        enter(enabled = true)
        assertTrue(lock.isLocked)

        lock.leave(lockOnLeave = false)
        enter(enabled = false)
        assertTrue(lock.isLocked)
        lock.unlock()
        auth.answer(success = true)
        lock.leave(lockOnLeave = false)
        enter(enabled = false)
        assertFalse(lock.isLocked)
        assertTrue(lock.canRenderThumbnails)
    }

    @Test fun authenticationMatchesPlatformSupport() {
        assertEquals(PrivateAuthMethod.CREDENTIAL, privateAuthMethod(26))
        assertEquals(PrivateAuthMethod.CREDENTIAL, privateAuthMethod(27))
        assertEquals(PrivateAuthMethod.STRONG_BIOMETRIC_THEN_CREDENTIAL, privateAuthMethod(28))
        assertEquals(PrivateAuthMethod.STRONG_BIOMETRIC_THEN_CREDENTIAL, privateAuthMethod(29))
        assertEquals(PrivateAuthMethod.BIOMETRIC_OR_CREDENTIAL, privateAuthMethod(30))
        assertEquals(PrivateAuthMethod.BIOMETRIC_OR_CREDENTIAL, privateAuthMethod(36))
    }

    @Test fun everySupportedApiReachesAuthenticationBeforeAnyUnsupportedRuntimeMessage() {
        for (api in listOf(26, 27, 28, 29, 30, 36)) {
            val auth = FakeAuthenticator()
            val lock = PrivateTabLock(auth) {}
            lock.enter(true)
            lock.setForeground(true)
            lock.leave(true)
            lock.enter(true)
            lock.setForeground(true)
            assertEquals(PrivateTabSurface.LOCKED, privateTabSurface(api, lock.isLocked))
            lock.unlock()
            assertEquals(1, auth.requests.size)
            auth.answer(true)
            assertEquals(if (api < 29) PrivateTabSurface.UNSUPPORTED else PrivateTabSurface.TABS,
                privateTabSurface(api, lock.isLocked))
        }
    }

    @Test fun directAndSwitcherEntryUpdateTheDefaultButMovingTabsDoesNot() {
        val first = "https://example.invalid/first"
        val next = "https://example.invalid/next"
        assertEquals(first, privateLaunchStartPage(true, listOf(first)))
        assertEquals(next, privateLaunchStartPage(true, listOf(next)))
        assertEquals(null, privateLaunchStartPage(false, listOf(next)))
        assertEquals(null, privateLaunchStartPage(true, emptyList()))
    }

    private fun enter(enabled: Boolean = true) {
        lock.enter(lockOnLeave = enabled)
        lock.setForeground(true)
    }

    private fun leaveAndReturn() {
        enter()
        lock.leave(lockOnLeave = true)
        enter()
    }

    private class FakeAuthenticator : PrivateTabAuthenticator {
        val requests = mutableListOf<(Boolean) -> Unit>()
        var cancellations = 0

        override fun authenticate(result: (Boolean) -> Unit) {
            requests.add(result)
        }

        override fun cancel() {
            cancellations++
        }

        fun answer(success: Boolean, attempt: Int = requests.lastIndex) {
            requests[attempt](success)
        }
    }
}
