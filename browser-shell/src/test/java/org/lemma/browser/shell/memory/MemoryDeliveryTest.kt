// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryDeliveryTest {
    private val draft = BrowsingMemory("synthetic-memory", MemoryCategory.HOBBIES, "Rewatch fixture woodworking")

    @Test fun acceptedDirectKeepRetriesOnlyTheFailedLocalWrite() {
        val file = FailingFile()
        val inbox = MemoryInbox(file)
        inbox.choose(setOf(draft.category))
        inbox.propose(listOf(draft))
        val delivered = mutableListOf<BrowsingMemory>()
        val sink = KeptMemorySink { delivered.add(it).also { file.failNextWrite = true } }
        assertTrue(runCatching { inbox.keep(draft.id, "My woodworking interest", sink) }.exceptionOrNull() is IOException)
        assertEquals(listOf(draft), inbox.state().pending)
        assertFalse(inbox.keep(draft.id, "Different owner text", sink))
        assertTrue(inbox.keep(draft.id, "My woodworking interest", sink))
        assertEquals(listOf(draft.copy(text = "My woodworking interest")), delivered)
        assertEquals(delivered, file.snapshot.kept)
        assertTrue(file.snapshot.pending.isEmpty())
        assertFalse(inbox.keep(draft.id, "My woodworking interest", sink))
    }

    @Test fun acceptedUndoableKeepRetriesOnlyTheFailedLocalWrite() {
        val file = FailingFile()
        val inbox = MemoryInbox(file)
        inbox.choose(setOf(draft.category))
        inbox.propose(listOf(draft))
        val change = requireNotNull(inbox.keepForUndo(draft.id, "My woodworking interest"))
        val delivered = mutableListOf<BrowsingMemory>()
        val sink = KeptMemorySink { delivered.add(it).also { file.failNextWrite = true } }
        assertTrue(runCatching { inbox.commit(change, sink) }.exceptionOrNull() is IOException)
        assertEquals(listOf(change.saved), file.snapshot.uncommittedKeeps)
        assertTrue(inbox.commit(change, sink))
        assertTrue(inbox.commit(change, sink))
        assertEquals(listOf(change.saved), delivered)
        assertEquals(delivered, file.snapshot.kept)
        assertTrue(file.snapshot.uncommittedKeeps.isEmpty())
    }

    private class FailingFile : MemoryStateFile {
        var snapshot = MemoryInboxState()
        var failNextWrite = false
        override fun read() = snapshot
        override fun write(state: MemoryInboxState) {
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("Synthetic local write failure")
            }
            snapshot = state
        }
    }
}
