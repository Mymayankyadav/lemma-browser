// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryUndoTest {
    @Test fun rapidDeletesAndAnInformationalNoticeKeepEveryUndo() {
        val removed = mutableSetOf("visit-one", "visit-two")
        val undo = LibraryUndo()
        undo.add { removed.remove("visit-one") }
        undo.add { removed.remove("visit-two") }
        undo.add(null) // Copy link and other notices have no undo action of their own.
        assertTrue(undo.pending)
        undo.restore()
        assertTrue(removed.isEmpty())
        assertFalse(undo.pending)
        undo.restore()
        assertTrue(removed.isEmpty())
    }

    @Test fun expirationReleasesActionsWithoutRestoringDeletedRows() {
        var restored = 0
        val undo = LibraryUndo()
        undo.add { restored++ }
        undo.expire()
        undo.restore()
        assertEquals(0, restored)
    }
}
