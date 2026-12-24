// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

internal data class MemoryInboxState(
    val categories: Set<MemoryCategory> = emptySet(),
    val pending: List<BrowsingMemory> = emptyList(),
    val kept: List<BrowsingMemory> = emptyList(),
    val dismissed: Set<String> = emptySet(),
    val uncommittedKeeps: List<BrowsingMemory> = emptyList(),
    val editedDrafts: Set<String> = emptySet(),
    val origins: Map<String, MemoryOrigin> = emptyMap(),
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
    // Source removal updates the same token the UI already holds; it must remain undoable.
    var origin: MemoryOrigin?

    data class Kept(override val memory: BrowsingMemory, override val index: Int, val saved: BrowsingMemory, override var origin: MemoryOrigin? = null) : MemoryChange
    data class Rejected(override val memory: BrowsingMemory, override val index: Int, val edited: Boolean, override var origin: MemoryOrigin? = null) : MemoryChange
    data class Removed(override val memory: BrowsingMemory, override val index: Int, override var origin: MemoryOrigin? = null) : MemoryChange
}

/** The job and the owner use one executor; history deletion also holds this same monitor. */
internal class MemoryInbox(private val stateFile: MemoryStateFile) : MemorySink {
    private val undoable = mutableMapOf<String, MemoryChange>()
    private var recovered = false
    private var revision = 0L

    @Synchronized fun state(): MemoryInboxState {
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
        save(after)
        recovered = true
        return after
    }

    @Synchronized fun choose(categories: Set<MemoryCategory>) {
        val before = state()
        // Category choices suppress suggestions. Keep the owner's drafts available for re-enabling.
        val pending = before.pending.filter { it.category in categories || it.id in before.editedDrafts }
        save(before.copy(categories = categories, pending = pending,
            editedDrafts = before.editedDrafts.intersect(pending.map(BrowsingMemory::id).toSet())))
    }

    @Synchronized override fun propose(memories: List<BrowsingMemory>) = propose(memories, emptyMap())

    @Synchronized fun proposalRevision(): Long = revision

    @Synchronized fun propose(proposals: MemoryProposals, expectedRevision: Long) {
        if (revision == expectedRevision) propose(proposals.memories, proposals.origins)
    }

    private fun propose(memories: List<BrowsingMemory>, origins: Map<String, MemoryOrigin>) {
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
        val added = origins.filterKeys { it !in existing && it !in resolved }
        if (pending != before.pending) save(before.copy(pending = pending, origins = before.origins + added))
    }

    @Synchronized fun reject(id: String) {
        rejectForUndo(id)?.let { commit(it, null) }
    }

    @Synchronized fun keep(id: String, ownerText: String, sink: KeptMemorySink?): Boolean {
        val before = state()
        val change = keepChange(before, id, ownerText) ?: return false
        if (sink != null && !sink.keep(change.saved)) return false
        saveKeep(before, change, undoable = false)
        undoable.remove(id)
        return true
    }

    @Synchronized fun keepForUndo(id: String, ownerText: String): MemoryChange.Kept? {
        val before = state()
        val change = keepChange(before, id, ownerText) ?: return null
        saveKeep(before, change, undoable = true)
        undoable[id] = change
        return change
    }

    @Synchronized fun rejectForUndo(id: String): MemoryChange.Rejected? {
        val before = state()
        val index = before.pending.indexOfFirst { it.id == id && it.category in before.categories }
        if (index < 0) return null
        val change = MemoryChange.Rejected(before.pending[index], index, id in before.editedDrafts, before.origins[id])
        save(before.copy(
            pending = before.pending.filterNot { it.id == id },
            dismissed = before.dismissed + id,
            editedDrafts = before.editedDrafts - id,
        ))
        undoable[id] = change
        return change
    }

    @Synchronized fun removeForUndo(id: String): MemoryChange.Removed? {
        val before = state()
        val index = before.kept.indexOfFirst { it.id == id }
        if (index < 0) return null
        val change = MemoryChange.Removed(before.kept[index], index, before.origins[id])
        // This newer owner choice supersedes any pending Keep for the same memory. Retire the
        // recovery marker with the row so either callback order (or a restart) sees the removal.
        save(before.copy(
            kept = before.kept.filterNot { it.id == id },
            dismissed = before.dismissed + id,
            uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id == id },
        ))
        undoable[id] = change
        return change
    }

    @Synchronized fun undo(change: MemoryChange): Boolean {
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
        save(after.copy(origins = after.origins + listOfNotNull(change.origin?.let { id to it }).toMap()))
        undoable.remove(id)
        return true
    }

    /** Local choices are already on disk; only an un-undone Keep may reach its original host sink. */
    @Synchronized fun commit(change: MemoryChange, sink: KeptMemorySink?): Boolean {
        val id = change.memory.id
        if (undoable[id] !== change) return true
        var delivered = true
        if (change is MemoryChange.Kept) {
            delivered = sink == null || runCatching { sink.keep(change.saved) }.getOrDefault(false)
            val before = state()
            if (!delivered && change.saved.category in before.categories) {
                undo(change)
                return false
            }
            save(before.copy(uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id == id }))
        }
        undoable.remove(id)
        return delivered
    }

    /** An old row has no invented date: only an all-time choice can clear it by note time. */
    @Synchronized fun countNotes(since: Long, until: Long): Int = state().let { before ->
        activeIds(before).count { id -> noteInRange(before.origins[id], since, until) }
    }

    @Synchronized fun clearNotes(since: Long, until: Long): Int = erase { noteInRange(it, since, until) }

    @Synchronized fun clearSourceHistory(since: Long, until: Long): Int =
        stripSources { it.at in since..until }

    @Synchronized fun clearSourceVisits(ids: Set<String>): Int = stripSources { it.id in ids }

    private fun stripSources(matches: (MemorySourceVisit) -> Boolean): Int {
        // A source read captured before even an empty clear cannot propose a note afterwards.
        revision++
        val before = state()
        val affected = activeIds(before).filter { before.origins[it]?.visits?.any(matches) == true }.toSet()
        val kept = (before.kept + before.uncommittedKeeps).map(BrowsingMemory::id).toSet()
        val discarded = (affected - kept).toMutableSet()
        val origins = before.origins.toMutableMap()
        for (id in affected) {
            if (id in kept) origins[id] = origins.getValue(id).withoutSources(matches)
            else origins.remove(id)
        }
        val undoSources = mutableListOf<Pair<MemoryChange, MemoryOrigin>>()
        for (change in undoable.values) {
            val origin = change.origin ?: continue
            if (origin.visits.none(matches)) continue
            if (change is MemoryChange.Rejected) discarded.add(change.memory.id)
            else undoSources.add(change to origin.withoutSources(matches))
        }
        if (affected.isEmpty() && discarded.isEmpty() && undoSources.isEmpty()) return 0
        save(before.copy(
            pending = before.pending.filterNot { it.id in discarded },
            uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id in discarded },
            editedDrafts = before.editedDrafts - discarded,
            dismissed = before.dismissed + discarded,
            origins = origins - discarded,
        ))
        discarded.forEach(undoable::remove)
        // Preserve identity so the existing Undo button restores the owner's words, with only
        // the remaining source details. Commit and explicit note deletion retain their guards.
        for ((change, origin) in undoSources) change.origin = origin
        return affected.size
    }

    private fun erase(matches: (MemoryOrigin?) -> Boolean): Int {
        // A captured history read must not propose anything after a deletion, even if no row matched.
        revision++
        val before = state()
        val active = activeIds(before)
        val ids = active.filter { matches(before.origins[it]) }.toSet() +
            undoable.filterValues { matches(it.origin) }.keys
        if (ids.isEmpty()) return 0
        save(before.copy(
            pending = before.pending.filterNot { it.id in ids },
            kept = before.kept.filterNot { it.id in ids },
            uncommittedKeeps = before.uncommittedKeeps.filterNot { it.id in ids },
            editedDrafts = before.editedDrafts - ids,
            dismissed = before.dismissed + ids,
            origins = before.origins - ids,
        ))
        ids.forEach(undoable::remove)
        return active.count { it in ids }
    }

    private fun noteInRange(origin: MemoryOrigin?, since: Long, until: Long): Boolean =
        if (origin == null) since == Long.MIN_VALUE && until == Long.MAX_VALUE
        else origin.recordedAt in since..until

    private fun activeIds(state: MemoryInboxState): Set<String> =
        (state.pending + state.kept + state.uncommittedKeeps).map(BrowsingMemory::id).toSet()

    private fun save(state: MemoryInboxState) =
        stateFile.write(state.copy(origins = state.origins.filterKeys { it in activeIds(state) }))

    private fun keepChange(before: MemoryInboxState, id: String, ownerText: String): MemoryChange.Kept? {
        val index = before.pending.indexOfFirst { it.id == id && it.category in before.categories }
        if (index < 0) return null
        val text = ownerText.trim().takeIf { it.isNotEmpty() && it.length <= 512 } ?: return null
        val draft = before.pending[index]
        return MemoryChange.Kept(draft, index, draft.copy(text = text), before.origins[id])
    }

    private fun saveKeep(before: MemoryInboxState, change: MemoryChange.Kept, undoable: Boolean) {
        save(before.copy(pending = before.pending.filterNot { it.id == change.memory.id }, kept = before.kept + change.saved,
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
