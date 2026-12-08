// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

object B40MemoryUndoCheck {
    private val first = BrowsingMemory("fixture-a", MemoryCategory.HOBBIES, "Often watch orchid care")
    private val second = BrowsingMemory("fixture-b", MemoryCategory.HOBBIES, "Often watch bookbinding")
    private val additional = BrowsingMemory("fixture-c", MemoryCategory.HOBBIES, "Often watch woodworking")

    @JvmStatic
    fun main(args: Array<String>) {
        keepUndoRestoresDraftAndPreventsUpload()
        dismissingKeepBeforeRemovingDeliversOnce()
        failedDeliveryReturnsDraft()
        rejectUndoAndCategoryChanges()
    }

    private fun keepUndoRestoresDraftAndPreventsUpload() {
        val file = InMemoryFile()
        val inbox = inbox(file)
        val uploads = mutableListOf<BrowsingMemory>()
        val sink = KeptMemorySink(uploads::add)
        check(inbox.keepForUndo(second.id, "   ") == null)
        val change = checkNotNull(inbox.keepForUndo(second.id, " I like bookbinding "))
        check(inbox.state().pending == listOf(first))
        check(MemoryInbox(file).state().kept == listOf(second.copy(text = "I like bookbinding")))
        check(uploads.isEmpty())
        inbox.propose(listOf(additional, second))
        check(inbox.undo(change))
        check(inbox.state().pending == listOf(additional, second, first))
        check(inbox.state().kept.isEmpty())
        val replacement = checkNotNull(inbox.keepForUndo(second.id, "I like bookbinding"))
        check(inbox.commit(change, sink) && uploads.isEmpty())
        check(!inbox.undo(change) && inbox.undo(replacement))
        check(uploads.isEmpty())
    }

    private fun dismissingKeepBeforeRemovingDeliversOnce() {
        val inbox = inbox()
        val uploads = mutableListOf<BrowsingMemory>()
        val sink = KeptMemorySink(uploads::add)
        val keep = checkNotNull(inbox.keepForUndo(first.id, "I grow orchids"))
        val edited = first.copy(text = "I grow orchids")
        // Opening a new pane closes the Keep snackbar before a later mutation is submitted.
        check(inbox.commit(keep, sink))
        check(inbox.commit(keep, sink) && uploads == listOf(edited))
        val remove = checkNotNull(inbox.removeForUndo(first.id))
        check(inbox.state().kept.isEmpty())
        inbox.propose(listOf(first))
        check(first !in inbox.state().pending)
        check(inbox.undo(remove) && inbox.state().kept == listOf(edited))
        check(first.id !in inbox.state().dismissed && uploads == listOf(edited))
        val secondRemove = checkNotNull(inbox.removeForUndo(first.id))
        check(inbox.commit(secondRemove, sink) && !inbox.undo(secondRemove))
        check(inbox.state().kept.isEmpty() && uploads == listOf(edited))
    }

    private fun failedDeliveryReturnsDraft() {
        val inbox = inbox()
        val change = checkNotNull(inbox.keepForUndo(first.id, "Edited"))
        check(!inbox.commit(change, KeptMemorySink { false }))
        check(inbox.state().pending == listOf(first, second) && inbox.state().kept.isEmpty())
        val retry = checkNotNull(inbox.keepForUndo(first.id, "Edited"))
        check(!inbox.commit(retry, KeptMemorySink { error("simulated unavailable host") }))
        check(inbox.state().pending == listOf(first, second) && inbox.state().kept.isEmpty())
    }

    private fun rejectUndoAndCategoryChanges() {
        val inbox = inbox()
        val reject = checkNotNull(inbox.rejectForUndo(first.id))
        inbox.propose(listOf(first))
        check(inbox.state().pending == listOf(second))
        check(inbox.undo(reject))
        check(inbox.state().pending == listOf(first, second) && inbox.state().dismissed.isEmpty())

        val rejectAgain = checkNotNull(inbox.rejectForUndo(first.id))
        inbox.choose(emptySet())
        check(!inbox.undo(reject) && inbox.undo(rejectAgain))
        check(inbox.state().pending.isEmpty() && inbox.state().dismissed.isEmpty())
        inbox.choose(setOf(MemoryCategory.HOBBIES))
        inbox.propose(listOf(first))
        check(inbox.state().pending == listOf(first))
    }

    private fun inbox(file: InMemoryFile = InMemoryFile()) = MemoryInbox(file).apply {
        choose(setOf(MemoryCategory.HOBBIES))
        propose(listOf(first, second))
    }

    private class InMemoryFile : MemoryStateFile {
        private var current = MemoryInboxState()
        override fun read() = current
        override fun write(state: MemoryInboxState) { current = state }
    }
}
