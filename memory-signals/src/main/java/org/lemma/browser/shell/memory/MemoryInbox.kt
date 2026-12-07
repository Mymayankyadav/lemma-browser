// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

internal data class MemoryInboxState(
    val categories: Set<MemoryCategory> = emptySet(),
    val pending: List<BrowsingMemory> = emptyList(),
    val kept: List<BrowsingMemory> = emptyList(),
    val dismissed: Set<String> = emptySet(),
)

internal interface MemoryStateFile {
    fun read(): MemoryInboxState
    fun write(state: MemoryInboxState)
}

/** The job and the owner share a serial executor for mutations to this inbox. */
internal class MemoryInbox(private val stateFile: MemoryStateFile) : MemorySink {
    fun state(): MemoryInboxState = stateFile.read()

    fun choose(categories: Set<MemoryCategory>) {
        val before = state()
        stateFile.write(before.copy(categories = categories, pending = before.pending.filter { it.category in categories }))
    }

    override fun propose(memories: List<BrowsingMemory>) {
        val before = state()
        val resolved = before.dismissed + before.kept.map(BrowsingMemory::id)
        val incoming = memories.filter { it.category in before.categories && it.id !in resolved }
        val pending = (incoming + before.pending).distinctBy(BrowsingMemory::id).take(48)
        if (pending != before.pending) stateFile.write(before.copy(pending = pending))
    }

    fun reject(id: String) {
        val before = state()
        if (before.pending.none { it.id == id }) return
        stateFile.write(before.copy(pending = before.pending.filterNot { it.id == id }, dismissed = before.dismissed + id))
    }

    fun keep(id: String, ownerText: String, sink: KeptMemorySink?): Boolean {
        val before = state()
        val draft = before.pending.firstOrNull { it.id == id } ?: return false
        val text = ownerText.trim().takeIf { it.isNotEmpty() && it.length <= 512 } ?: return false
        val kept = draft.copy(text = text)
        if (sink != null && !sink.keep(kept)) return false
        stateFile.write(before.copy(pending = before.pending.filterNot { it.id == id }, kept = before.kept + kept))
        return true
    }
}
