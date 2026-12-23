// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingScrollTest {
    private val address = "https://reading.invalid/example"
    private fun visit(value: Boolean?) = ReadingPosition(address, 1000, 12, 1L, 2L, value)

    @Test fun privatePagesAndPrivateSessionsNeverReachTheDeferredWrite() {
        var writes = 0
        writePersonalReading(true, false) { writes++ }
        writePersonalReading(false, true) { writes++ }
        writePersonalReading(true, true) { writes++ }
        assertEquals(0, writes)
        writePersonalReading(false, false) { writes++ }
        assertEquals(1, writes)
    }

    @Test fun missingSignalsCannotEstablishThatThePageWasNeverScrolled() {
        val old = ReadingPosition(address, 1000, 12, 1L, 2L)
        assertNull(old.scrolled)
        assertNull(mergedScroll(null, null))
        assertNull(mergedScroll(old, false))
        assertNull(mergedScroll(visit(false), null))
        assertNull(mergedScroll(visit(null), null))
    }

    @Test fun aConfirmedScrollRemainsKnownOnEveryReturnVisit() {
        for (value in listOf(true, false, null)) {
            assertEquals(true, mergedScroll(visit(value), true))
            assertEquals(true, mergedScroll(visit(true), value))
        }
        assertEquals(true, mergedScroll(null, true))
    }

    @Test fun aNewVisitAfterDeletionHasNoPreviousScrollState() {
        assertEquals(false, mergedScroll(null, false))
        assertEquals(false, mergedScroll(visit(false), false))
        assertEquals(true, mergedScroll(visit(false), true))
        assertEquals(false, mergedScroll(null, false))
    }
}
