// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TabUndoWindowTest {
    @Test fun privateMaskKeepsTheExactLiveEntryUntilItsOriginalDeadline() {
        var clock = 0L
        val undo = TabUndoWindow<Any> { clock }
        val retainedPage = Any()
        undo.offer(retainedPage, 5_000L)
        clock = 1_000L
        assertNull(undo.visible(locked = true))
        assertSame(retainedPage, undo.retained)
        clock = 4_999L
        assertSame(retainedPage, undo.visible(locked = false))
        clock = 5_000L
        assertNull(undo.retained)
        assertNull(undo.visible(locked = false))
    }

    @Test fun unlockingAfterExpiryCannotRestartTheUndoWindow() {
        var clock = 0L
        val undo = TabUndoWindow<String> { clock }
        undo.offer("closed", 5_000L)
        clock = 6_000L
        assertNull(undo.visible(locked = true))
        assertNull(undo.visible(locked = false))
        undo.offer("next", 5_000L)
        assertEquals("next", undo.retained)
        undo.clear()
        assertNull(undo.retained)
    }

    @Test fun failedOptionalIconStartupUsesRetryInsteadOfEscapingViewConstruction() {
        var fallbacks = 0
        startIconReader({ throw IOException("synthetic startup storage failure") }, { fallbacks++ })
        startIconReader({ throw IllegalStateException("synthetic unavailable runtime") }, { fallbacks++ })
        startIconReader({}, { fallbacks++ })
        assertEquals(2, fallbacks)
    }
}
