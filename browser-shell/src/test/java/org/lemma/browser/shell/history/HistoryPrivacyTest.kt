// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPrivacyTest {
    @Test fun anUnattachedHostKeepsOrdinaryHistoryBehavior() {
        assertEquals(4, HistoryPrivacy.delete { 4 })
    }

    @Test fun oneErasureBeforeEveryBatchAndNoVisitArguments() {
        val order = mutableListOf<String>()
        HistoryPrivacy.install { order += "erase"; true }.use {
            val count = HistoryPrivacy.delete {
                List(3) { order += "delete" }.size
            }
            assertEquals(3, count)
            assertEquals(listOf("erase", "delete", "delete", "delete"), order)
        }
    }

    @Test fun refusalDoesNotRunTheMutation() {
        var changed = false
        HistoryPrivacy.install { false }.use {
            val result = runCatching { HistoryPrivacy.delete { changed = true } }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertFalse(changed)
        }
    }

    @Test fun failingEraserCannotPublishFalseSuccess() {
        val failure = IllegalStateException("storage unavailable")
        var changed = false
        HistoryPrivacy.install { throw failure }.use {
            val result = runCatching { HistoryPrivacy.delete { changed = true } }
            assertSame(failure, result.exceptionOrNull())
            assertFalse(changed)
        }
    }

    @Test fun failedStorageMutationDoesNotUndoErasure() {
        var retained = true
        HistoryPrivacy.install { retained = false; true }.use {
            val failure = IllegalStateException("Room unavailable")
            val result = runCatching { HistoryPrivacy.delete<Unit> { throw failure } }
            assertSame(failure, result.exceptionOrNull())
            assertFalse(retained)
        }
    }

    @Test fun installationNeverSilentlyReplacesAnotherLedger() {
        var count = 0
        HistoryPrivacy.install { count++; true }.use {
            assertTrue(runCatching { HistoryPrivacy.install { false } }.isFailure)
            HistoryPrivacy.delete { Unit }
            assertEquals(1, count)
        }
    }

    @Test fun staleHandleCannotRemoveNewRegistrationOfSameCallback() {
        var count = 0
        val erase = { count++; true }
        val stale = HistoryPrivacy.install(erase)
        stale.close()
        HistoryPrivacy.install(erase).use {
            stale.close()
            HistoryPrivacy.delete { Unit }
            assertEquals(1, count)
        }
        HistoryPrivacy.delete { Unit }
        assertEquals(1, count)
    }
}
