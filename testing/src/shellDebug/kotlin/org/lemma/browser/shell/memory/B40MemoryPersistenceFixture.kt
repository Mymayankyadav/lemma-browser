// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** Round-trips the actual additive JSON fields in a fresh, synthetic cache file. */
object B40MemoryPersistenceFixture {
    fun verify(context: Context) {
        val snapshot = File.createTempFile("b40-memory-fixture-", ".json", context.cacheDir)
        try {
            val generated = BrowsingMemory("fixture-edited", MemoryCategory.HOBBIES, "Generated fixture suggestion")
            val edited = generated.copy(text = "The owner's fixture edit")
            val storage = MemoryInboxFile(snapshot)
            storage.write(MemoryInboxState(categories = setOf(MemoryCategory.HOBBIES), pending = listOf(generated)))
            val inbox = MemoryInbox(storage)
            val keep = checkNotNull(inbox.keepForUndo(generated.id, edited.text))
            inbox.choose(emptySet())
            check(inbox.undo(keep))
            val reopened = MemoryInbox(MemoryInboxFile(snapshot))
            reopened.propose(listOf(generated))
            val hidden = reopened.state()
            check(hidden.pending == listOf(edited) && hidden.visibleDrafts.isEmpty() && hidden.kept.isEmpty())
            reopened.choose(setOf(generated.category))
            reopened.propose(listOf(generated))
            check(reopened.state().visibleDrafts == listOf(edited))
            checkNotNull(reopened.keepForUndo(edited.id, edited.text))
            val recovered = MemoryInbox(MemoryInboxFile(snapshot))
            recovered.propose(listOf(generated))
            check(recovered.state().pending == listOf(edited))
            check(recovered.state().kept.isEmpty() && recovered.state().uncommittedKeeps.isEmpty())

            val firstPane = checkNotNull(recovered.keepForUndo(edited.id, edited.text))
            val secondPane = checkNotNull(recovered.removeForUndo(edited.id))
            check(recovered.commit(firstPane, KeptMemorySink { error("The superseded Keep must not publish") }))
            check(recovered.commit(secondPane, null))
            val afterRemoval = MemoryInbox(MemoryInboxFile(snapshot))
            afterRemoval.propose(listOf(generated))
            val removed = afterRemoval.state()
            check(removed.pending.isEmpty() && removed.kept.isEmpty() && removed.uncommittedKeeps.isEmpty())
            check(removed.dismissed == setOf(edited.id))
        } finally {
            AtomicFile(snapshot).delete()
        }
    }
}
