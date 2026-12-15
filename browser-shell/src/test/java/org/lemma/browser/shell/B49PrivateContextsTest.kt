// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.profiles.PrivateContexts

class B49PrivateContextsTest {
    @Test fun ownerDriveStopAlwaysReachesPrivateEvenIfRunnerFails() {
        val calls = mutableListOf<String>()
        stopDriveAndPrivate({ calls.add("drive") }, { calls.add("private") })
        assertEquals(listOf("drive", "private"), calls)
        calls.clear()
        val failure = IllegalStateException("fixture runner failure")
        val result = runCatching {
            stopDriveAndPrivate({ calls.add("drive"); throw failure }, { calls.add("private") })
        }
        assertEquals(failure, result.exceptionOrNull())
        assertEquals(listOf("drive", "private"), calls)
    }

    @Test fun standaloneRootsAreDifferentAndChildrenKeepTheirRootUntilLastClose() {
        val cleared = mutableListOf<String>()
        val contexts = PrivateContexts { cleared.add(it) }
        val root = contexts.newRoot()
        val other = contexts.newRoot()
        assertNotEquals(root, other)
        contexts.retain(root)
        contexts.retain(root)
        contexts.retain(other)
        contexts.release(root)
        assertTrue(cleared.isEmpty())
        contexts.release(other)
        assertEquals(listOf(other), cleared)
        contexts.release(root)
        assertEquals(listOf(other, root), cleared)
        contexts.release(root)
        assertEquals(listOf(other, root), cleared)
    }

    @Test fun stopAfterIndividualCloseClearsOnlyRemainingRootsAndRetiresTheTray() {
        val cleared = mutableListOf<String>()
        val contexts = PrivateContexts { cleared.add(it) }
        val closed = contexts.newRoot()
        val live = contexts.newRoot()
        contexts.retain(closed)
        contexts.retain(live)
        contexts.retain(live)
        contexts.release(closed)
        contexts.stop()
        assertEquals(listOf(closed, live), cleared)
        contexts.release(live)
        contexts.release(live)
        assertEquals(listOf(closed, live, live), cleared)
        assertTrue(runCatching { contexts.retain(live) }.isFailure)
    }

    @Test fun stopClearsEveryLiveRootAndLateSessionCloseClearsAgain() {
        val cleared = mutableListOf<String>()
        val contexts = PrivateContexts { cleared.add(it) }
        val first = contexts.newRoot()
        val second = contexts.newRoot()
        contexts.retain(first)
        contexts.retain(first)
        contexts.retain(second)
        contexts.stop()
        contexts.stop()
        assertEquals(listOf(first, second), cleared)
        assertTrue(runCatching { contexts.newRoot() }.isFailure)
        assertTrue(runCatching { contexts.retain(first) }.isFailure)
        contexts.release(first)
        assertEquals(listOf(first, second), cleared)
        contexts.release(second)
        contexts.release(first)
        assertEquals(listOf(first, second, second, first), cleared)
        assertNotEquals(first, PrivateContexts {}.newRoot())
    }
}
