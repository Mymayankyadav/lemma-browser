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
        removingWhileAnotherPaneCanUndoKeepRetiresBothChoices()
        undoOfOverlappingRemovalRestoresTheEditedSavedMemory()
        restartDoesNotResurrectAnAlreadyRemovedKeep()
        failedDeliveryReturnsDraft()
        disablingCategoriesPreservesTheOwnersUndeliveredKeep()
        keepUndoPreservesEditsAcrossCategoryChanges()
        rejectUndoPreservesEditsAcrossCategoryChanges()
        hiddenEditsLeaveRoomForCurrentSuggestions()
        rejectUndoAndCategoryChanges()
        interruptedKeepReturnsEditedDraftAfterRestart()
        undoPreservesSuggestionsAddedWhileSnackbarIsVisible()
        ordinaryWeeklyRefreshKeepsTheExistingCapacityPolicy()
        ownerEditsSurviveRegenerationAndCapacityPressure()
    }

    private fun keepUndoRestoresDraftAndPreventsUpload() {
        val file = InMemoryFile()
        val inbox = inbox(file)
        val uploads = mutableListOf<BrowsingMemory>()
        val sink = KeptMemorySink(uploads::add)
        check(inbox.keepForUndo(second.id, "   ") == null)
        val change = checkNotNull(inbox.keepForUndo(second.id, " I like bookbinding "))
        check(inbox.state().pending == listOf(first))
        check(file.read().kept == listOf(second.copy(text = "I like bookbinding")))
        check(uploads.isEmpty())
        inbox.propose(listOf(additional, second))
        check(inbox.undo(change))
        check(inbox.state().pending == listOf(additional, second.copy(text = "I like bookbinding"), first))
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

    private fun removingWhileAnotherPaneCanUndoKeepRetiresBothChoices() {
        for (keepSettlesFirst in listOf(false, true)) {
            val file = InMemoryFile()
            val inbox = inbox(file)
            val uploads = mutableListOf<BrowsingMemory>()
            val sink = KeptMemorySink(uploads::add)
            val firstPane = checkNotNull(inbox.keepForUndo(first.id, "I grow orchids"))
            check(inbox.state().kept.single().text == "I grow orchids")
            val secondPane = checkNotNull(inbox.removeForUndo(first.id))

            check(file.read().uncommittedKeeps.isEmpty())
            check(MemoryInbox(file).state().pending == listOf(second))
            check(!inbox.undo(firstPane))
            for (change in if (keepSettlesFirst) listOf(firstPane, secondPane) else listOf(secondPane, firstPane)) {
                check(inbox.commit(change, sink))
            }
            check(uploads.isEmpty())
            val restarted = MemoryInbox(file)
            restarted.propose(listOf(first))
            val state = restarted.state()
            check(state.pending == listOf(second) && state.kept.isEmpty() && state.dismissed == setOf(first.id))
        }
    }

    private fun undoOfOverlappingRemovalRestoresTheEditedSavedMemory() {
        val file = InMemoryFile()
        val inbox = inbox(file)
        val edited = first.copy(text = "I grow orchids")
        val keep = checkNotNull(inbox.keepForUndo(first.id, edited.text))
        val remove = checkNotNull(inbox.removeForUndo(first.id))
        check(inbox.undo(remove))
        check(inbox.commit(keep, KeptMemorySink { error("The superseded Keep must not publish") }))
        val state = MemoryInbox(file).state()
        check(state.kept == listOf(edited) && state.pending == listOf(second))
        check(state.dismissed.isEmpty() && state.uncommittedKeeps.isEmpty())
    }

    private fun restartDoesNotResurrectAnAlreadyRemovedKeep() {
        val file = InMemoryFile()
        val orphaned = first.copy(text = "I grow orchids")
        file.write(MemoryInboxState(categories = setOf(first.category), pending = listOf(second),
            dismissed = setOf(first.id), uncommittedKeeps = listOf(orphaned)))
        val state = MemoryInbox(file).state()
        check(state.pending == listOf(second) && state.kept.isEmpty())
        check(state.dismissed == setOf(first.id) && state.uncommittedKeeps.isEmpty())
    }

    private fun failedDeliveryReturnsDraft() {
        val inbox = inbox()
        val change = checkNotNull(inbox.keepForUndo(first.id, "Edited"))
        check(!inbox.commit(change, KeptMemorySink { false }))
        check(inbox.state().pending == listOf(first.copy(text = "Edited"), second) && inbox.state().kept.isEmpty())
        val retry = checkNotNull(inbox.keepForUndo(first.id, "Edited"))
        check(!inbox.commit(retry, KeptMemorySink { error("simulated unavailable host") }))
        check(inbox.state().pending == listOf(first.copy(text = "Edited"), second) && inbox.state().kept.isEmpty())
    }

    private fun disablingCategoriesPreservesTheOwnersUndeliveredKeep() {
        for (interrupted in listOf(false, true)) {
            val file = InMemoryFile()
            val inbox = inbox(file)
            val edited = first.copy(text = "My orchid preference")
            val keep = checkNotNull(inbox.keepForUndo(first.id, edited.text))
            inbox.choose(emptySet())
            if (!interrupted) check(!inbox.commit(keep, KeptMemorySink { false }))
            val reopened = MemoryInbox(file)
            val state = reopened.state()
            check(state.kept == listOf(edited) && state.pending.isEmpty() && state.uncommittedKeeps.isEmpty())
            reopened.choose(setOf(first.category))
            reopened.propose(listOf(first))
            check(reopened.state().pending.isEmpty() && reopened.state().kept == listOf(edited))
        }
    }

    private fun keepUndoPreservesEditsAcrossCategoryChanges() {
        for (disableBeforeUndo in listOf(false, true)) {
            val file = InMemoryFile()
            val inbox = inbox(file)
            val edited = first.copy(text = "I grow orchids for the scent")
            val keep = checkNotNull(inbox.keepForUndo(first.id, edited.text))
            if (disableBeforeUndo) inbox.choose(emptySet())
            check(inbox.undo(keep))
            if (!disableBeforeUndo) inbox.choose(emptySet())

            val reopened = MemoryInbox(file)
            reopened.propose(listOf(first, second))
            val hidden = reopened.state()
            check(hidden.pending == listOf(edited) && hidden.visibleDrafts.isEmpty())
            check(hidden.kept.isEmpty() && hidden.uncommittedKeeps.isEmpty())
            check(reopened.keepForUndo(first.id, edited.text) == null && reopened.rejectForUndo(first.id) == null)
            check(reopened.commit(keep, KeptMemorySink { error("An undone Keep must not publish") }))
            reopened.choose(setOf(first.category))
            check(reopened.state().visibleDrafts == listOf(edited))
            reopened.propose(listOf(first))
            check(reopened.state().visibleDrafts == listOf(edited))
        }
    }

    private fun rejectUndoPreservesEditsAcrossCategoryChanges() {
        val file = InMemoryFile()
        val inbox = inbox(file)
        val edited = first.copy(text = "Only grow indoor orchids")
        val keep = checkNotNull(inbox.keepForUndo(first.id, edited.text))
        check(inbox.undo(keep))
        val reject = checkNotNull(inbox.rejectForUndo(edited.id))
        inbox.choose(emptySet())
        check(inbox.undo(reject))

        val reopened = MemoryInbox(file)
        check(reopened.state().visibleDrafts.isEmpty() && reopened.state().dismissed.isEmpty())
        reopened.choose(setOf(first.category))
        reopened.propose(listOf(first))
        check(reopened.state().visibleDrafts == listOf(edited))
    }

    private fun hiddenEditsLeaveRoomForCurrentSuggestions() {
        val inbox = inbox()
        val edited = first.copy(text = "I grow orchids")
        check(inbox.undo(checkNotNull(inbox.keepForUndo(first.id, edited.text))))
        val food = BrowsingMemory("fixture-food", MemoryCategory.FOOD, "Often read about tea")
        val generated = (0 until 48).map { food.copy(id = "food-$it") }
        inbox.choose(setOf(food.category))
        inbox.propose(generated)
        check(inbox.state().visibleDrafts == generated)
        check(inbox.state().pending.single { it.id == first.id } == edited)

        val reject = checkNotNull(inbox.rejectForUndo(generated.first().id))
        inbox.propose(listOf(food))
        check(inbox.state().visibleDrafts == listOf(food) + generated.drop(1))
        check(inbox.undo(reject))
        check(inbox.state().visibleDrafts.toSet() == (generated + food).toSet())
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

    private fun interruptedKeepReturnsEditedDraftAfterRestart() {
        val file = InMemoryFile()
        val beforeRestart = inbox(file)
        val edited = first.copy(text = "My edited orchid preference")
        checkNotNull(beforeRestart.keepForUndo(first.id, edited.text))
        check(file.read().uncommittedKeeps == listOf(edited))
        val restarted = MemoryInbox(file)
        check(restarted.state().kept.isEmpty())
        check(restarted.state().pending == listOf(edited, second))
        check(restarted.state().uncommittedKeeps.isEmpty())
        val delivered = mutableListOf<BrowsingMemory>()
        val choice = checkNotNull(restarted.keepForUndo(first.id, edited.text))
        check(restarted.commit(choice, KeptMemorySink(delivered::add)))
        check(delivered == listOf(edited))
        check(MemoryInbox(file).state().kept == listOf(edited))
        check(file.read().uncommittedKeeps.isEmpty())
    }

    private fun undoPreservesSuggestionsAddedWhileSnackbarIsVisible() {
        val file = InMemoryFile()
        val inbox = MemoryInbox(file)
        inbox.choose(setOf(MemoryCategory.HOBBIES))
        val originals = (0 until 48).map { first.copy(id = "full-inbox-$it") }
        inbox.propose(originals)
        val removed = checkNotNull(inbox.rejectForUndo(originals.first().id))
        inbox.propose(listOf(additional))
        check(inbox.state().pending.size == 48)
        check(inbox.undo(removed))
        check(inbox.state().pending.toSet() == (originals + additional).toSet())
        // Once Undo has resolved, the existing weekly latest-first policy applies again.
        inbox.propose(listOf(second))
        check(inbox.state().pending.first() == second && inbox.state().pending.size == 48)
    }

    private fun ordinaryWeeklyRefreshKeepsTheExistingCapacityPolicy() {
        val inbox = MemoryInbox(InMemoryFile())
        inbox.choose(setOf(MemoryCategory.HOBBIES))
        val originals = (0 until 48).map { first.copy(id = "legacy-inbox-$it") }
        inbox.propose(originals)
        inbox.propose(listOf(additional))
        check(inbox.state().pending == listOf(additional) + originals.take(47))
    }

    private fun ownerEditsSurviveRegenerationAndCapacityPressure() {
        for (interrupted in listOf(false, true)) {
            val file = InMemoryFile()
            var inbox = inbox(file)
            val ownerText = "The owner's edited orchid preference"
            val keep = checkNotNull(inbox.keepForUndo(first.id, ownerText))
            if (interrupted) inbox = MemoryInbox(file) else check(inbox.undo(keep))
            inbox.propose(listOf(first, second))
            check(inbox.state().pending.single { it.id == first.id }.text == ownerText)
            inbox = MemoryInbox(file)
            inbox.propose((0 until 48).map { additional.copy(id = "new-week-$it") } + first)
            check(inbox.state().pending.single { it.id == first.id }.text == ownerText)
            check(inbox.state().pending.size == 48)
            inbox.reject(first.id)
            check(first.id !in inbox.state().editedDrafts)
        }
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
