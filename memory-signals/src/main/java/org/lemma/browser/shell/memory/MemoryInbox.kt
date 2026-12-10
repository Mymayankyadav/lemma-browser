// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

internal data class MemoryInboxState(
    val categories: Set<MemoryCategory> = emptySet(),
    val pending: List<BrowsingMemory> = emptyList(),
    val kept: List<BrowsingMemory> = emptyList(),
    val dismissed: Set<String> = emptySet(),
    val uncommittedKeeps: List<BrowsingMemory> = emptyList(),
    val editedDrafts: Set<String> = emptySet(),
) {
    val visibleDrafts: List<BrowsingMemory> get() = pending.filter { it.category in categories }
}

internal interface MemoryStateFile {
    fun read(): MemoryInboxState
    fun write(state: MemoryInboxState)
}

internal sealed interface MemoryChange {
    val memory: BrowsingMemory
    val index: Int

    data class Kept(override val memory: BrowsingMemory, override val index: Int, val saved: BrowsingMemory) : MemoryChange
    data class Rejected(override val memory: BrowsingMemory, override val index: Int, val edited: Boolean) : MemoryChange
    data class Removed(override val memory: BrowsingMemory, override val index: Int) : MemoryChange
}

/** The job and the owner share a serial executor for mutations to this inbox. */
internal class MemoryInbox(private val stateFile: MemoryStateFile) : MemorySink {
    private val undoable = mutableMapOf<String, MemoryChange>()
    // A successful host callback must not be repeated just because the following local write failed.
    // This receipt belongs to this inbox instance; restart delivery still uses the sink's stable ID.
    private val acceptedKeeps = mutableMapOf<String, BrowsingMemory>()
    private var recovered = false

    fun state(): MemoryInboxState {
        val before = stateFile.read()
        if (recovered || before.uncommittedKeeps.isEmpty()) {
            recovered = true
            return before
        }
        // A callback cannot survive process death. Return its edited text to review, rather
        // than silently claiming delivery or replaying it to a different host/account.
        val interrupted = before.uncommittedKeeps
        val ids = interrupted.map(BrowsingMemory::id).toSet()
        val savedIds = before.kept.map(BrowsingMemory::id).toSet()
        val restored = interrupted.filter { it.id in savedIds && it.id !in before.dismissed && it.category in before.categories }
        val removed = restored.map(BrowsingMemory::id).toSet() + ids.intersect(before.dismissed)
        val after = before.copy(
            pending = (restored + before.pending)
                .distinctBy(BrowsingMemory::id),
            // A disabled category only suppresses suggestions. Preserve the owner's local Keep.
            kept = before.kept.filterNot { it.id in removed },
            uncommittedKeeps = emptyList(),
            editedDrafts = before.editedDrafts + restored.map(BrowsingMemory::id),
        )
        stateFile.write(after)
        recovered = true
        return after
    }

    fun choose(categories: Set<MemoryCategory>) {
        val before = state()
        // Category choices suppress suggestions. Keep the owner's drafts available for re-enabling.
        val pending = before.pending.filter { it.category in categories || it.id in before.editedDrafts }
        stateFile.write(before.copy(categories = categories, pending = pending,
            editedDrafts = before.editedDrafts.intersect(pending.map(BrowsingMemory::id).toSet())))
    }

    override fun propose(memories: List<BrowsingMemory>) {
        val before = state()
        val resolved = before.dismissed + before.kept.map(BrowsingMemory::id)
        val edited = before.pending.filter { it.id in before.editedDrafts }.associateBy(BrowsingMemory::id)
        val incoming = memories.filter { it.category in before.categories && it.id !in resolved }
            .map { edited[it.id] ?: it }
        val existing = before.pending.map(BrowsingMemory::id).toSet()
        val pending = if (undoable.values.any { it is MemoryChange.Kept || it is MemoryChange.Rejected }) {
            val room = (PENDING_LIMIT - before.visibleDrafts.size).coerceAtLeast(0)
            incoming.filterNot { it.id in existing }.distinctBy(BrowsingMemory::id).take(room) + before.pending
        } else {
            val merged = (incoming + before.pending).distinctBy(BrowsingMemory::id)
            val visibleEdits = edited.values.count { it.category in before.categories }
            val generated = merged.filterNot { it.id in edited }
                .take((PENDING_LIMIT - visibleEdits).coerceAtLeast(0)).map(BrowsingMemory::id).toSet()
            merged.filter { it.id in edited || it.id in generated }
        }
        if (pending != before.pending) stateFile.write(before.copy(pending = pending))
    }

    fun reject(id: String) {
        rejectForUndo(id)?.let { commit(it, null) }
    }

    fun keep(id: String, ownerText: String, sink: KeptMemorySink?): Boolean {
        val before = state()
        val change = keepChange(before, id, ownerText) ?: return false
        val accepted = acceptedKeeps[id]
        if (accepted != null && accepted != change.saved) return false
        if (accepted == null && sink != null) {
            if (!sink.keep(change.saved)) return false
            acceptedKeeps[id] = change.saved
        }
        saveKeep(before, change, undoable = false)
        acceptedKeeps.remove(id)
        undoable.remove(id)
        return true
    }

    fun keepForUndo(id: String, ownerText: String): MemoryChange.Kept? {
        if (id in acceptedKeeps) return null
        val before = state()
        val change = keepChange(before, id, ownerText) ?: return null
        saveKeep(before, change, undoable = true)
        undoable[id] = change
        return change
    }

    fun rejectForUndo(id: String): MemoryChange.Rejected? {
        val before = state()
        val index = before.pending.indexOfFirst { it.id == id && it.category in before.categories }
        if (index < 0) return null
        val change = MemoryChange.Rejected(before.pending[index], index, id in before.editedDrafts)
        stateFile.write(before.copy(
            pending = before.pending.filterNot { it.id == id },
            dismissed = before.dismissed + id,
            editedDrafts = before.editedDrafts - id,
        ))
        undoable[id] = change
        return change
    }

    fun removeForUndo(id: String): MemoryChange.Removed? {
        val before = state()
        val index = before.kept.indexOfFirst { it.id == id }
        if (index < 0) return null
        val change = MemoryChange.Removed(before.kept[index], index)
        // This newer owner choice supersedes any pending Keep for the same memory. Retire the
        // recovery marker with the row so either callback order (or a restart) sees the removal.
        stateFile.write(before.copy(
            kept = before.kept.filterNot { it.id == id },
            dismissed = before.dismissed + id,
            uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id == id },
        ))
        undoable[id] = change
        return change
    }

    fun undo(change: MemoryChange): Boolean {
        val id = change.memory.id
        if (undoable[id] !== change) return false
        val before = state()
        val after = when (change) {
            is MemoryChange.Kept -> before.copy(
                pending = restore(before.pending, change.copy(memory = change.saved)),
                kept = before.kept.filterNot { it.id == id },
                uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id == id },
                editedDrafts = before.editedDrafts + id,
            )
            is MemoryChange.Rejected -> {
                val pending = if (change.edited || change.memory.category in before.categories) {
                    restore(before.pending, change)
                } else before.pending
                before.copy(pending = pending, dismissed = before.dismissed - id,
                    editedDrafts = if (change.edited) before.editedDrafts + id else before.editedDrafts)
            }
            is MemoryChange.Removed -> before.copy(kept = restore(before.kept, change), dismissed = before.dismissed - id)
        }
        stateFile.write(after)
        undoable.remove(id)
        return true
    }

    /** Local choices are already on disk; only an un-undone Keep may reach its original host sink. */
    fun commit(change: MemoryChange, sink: KeptMemorySink?): Boolean {
        val id = change.memory.id
        if (undoable[id] !== change) return true
        var delivered = true
        if (change is MemoryChange.Kept) {
            delivered = acceptedKeeps[id] == change.saved || sink == null ||
                runCatching { sink.keep(change.saved) }.getOrDefault(false).also { accepted ->
                    if (accepted) acceptedKeeps[id] = change.saved
                }
            val before = state()
            if (!delivered && change.saved.category in before.categories) {
                undo(change)
                return false
            }
            stateFile.write(before.copy(uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id == id }))
            acceptedKeeps.remove(id)
        }
        undoable.remove(id)
        return delivered
    }

    private fun keepChange(before: MemoryInboxState, id: String, ownerText: String): MemoryChange.Kept? {
        val index = before.pending.indexOfFirst { it.id == id && it.category in before.categories }
        if (index < 0) return null
        val text = ownerText.trim().takeIf { it.isNotEmpty() && it.length <= 512 } ?: return null
        val draft = before.pending[index]
        return MemoryChange.Kept(draft, index, draft.copy(text = text))
    }

    private fun saveKeep(before: MemoryInboxState, change: MemoryChange.Kept, undoable: Boolean) {
        stateFile.write(before.copy(pending = before.pending.filterNot { it.id == change.memory.id }, kept = before.kept + change.saved,
            editedDrafts = before.editedDrafts - change.memory.id,
            uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id == change.memory.id } +
                if (undoable) listOf(change.saved) else emptyList()))
    }

    private fun restore(rows: List<BrowsingMemory>, change: MemoryChange) =
        rows.filterNot { it.id == change.memory.id }.toMutableList().apply {
            add(change.index.coerceAtMost(size), change.memory)
        }

    private companion object {
        const val PENDING_LIMIT = 48
    }
}
