// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import org.lemma.browser.shell.history.HistoryEntry

/** Personal, on-device provenance. It is deliberately separate from the owner-kept summary. */
internal data class MemoryOrigin(
    val recordedAt: Long,
    val pageCount: Int,
    val title: String?,
    val address: String?,
    val visits: List<MemorySourceVisit>,
) {
    val hasSource: Boolean get() = pageCount > 0 && visits.isNotEmpty()

    fun touches(since: Long, until: Long): Boolean = visits.any { it.at in since..until }
    fun touches(ids: Set<String>): Boolean = visits.any { it.id in ids }

    /** Keep the note's own date, but never carry a cleared visit into its caption or Undo. */
    fun withoutSources(matches: (MemorySourceVisit) -> Boolean): MemoryOrigin {
        val remaining = visits.filterNot(matches).map { visit ->
            // An older one-page snapshot still tells us the page of every remaining visit.
            if (pageCount == 1 && address != null && visit.address == null) visit.copy(title = title, address = address)
            else visit
        }
        val pages = if (remaining.all { it.address != null }) remaining.distinctBy(MemorySourceVisit::address)
            else emptyList()
        val single = pages.singleOrNull()
        // Older multi-page snapshots lack per-visit addresses. Preserve their remaining visit
        // identities without inventing which page, title or count remains after a partial clear.
        return copy(pageCount = pages.size, title = single?.title, address = single?.address, visits = remaining)
    }

    companion object {
        fun from(visits: List<HistoryEntry>, now: Long): MemoryOrigin {
            require(visits.isNotEmpty())
            val pages = visits.distinctBy(HistoryEntry::address)
            val single = pages.singleOrNull()
            return MemoryOrigin(now, pages.size, single?.title, single?.address,
                visits.distinctBy(HistoryEntry::id).map { MemorySourceVisit(it.id, it.visitedAt, it.title, it.address) })
        }
    }
}

internal data class MemorySourceVisit @JvmOverloads constructor(
    val id: String,
    val at: Long,
    val title: String? = null,
    val address: String? = null,
)
internal data class MemoryProposals(val memories: List<BrowsingMemory>, val origins: Map<String, MemoryOrigin>)
