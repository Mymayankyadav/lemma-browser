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
    fun touches(since: Long, until: Long): Boolean = visits.any { it.at in since..until }
    fun touches(ids: Set<String>): Boolean = visits.any { it.id in ids }

    companion object {
        fun from(visits: List<HistoryEntry>, now: Long): MemoryOrigin {
            require(visits.isNotEmpty())
            val pages = visits.distinctBy(HistoryEntry::address)
            val single = pages.singleOrNull()
            return MemoryOrigin(now, pages.size, single?.title, single?.address,
                visits.distinctBy(HistoryEntry::id).map { MemorySourceVisit(it.id, it.visitedAt) })
        }
    }
}

internal data class MemorySourceVisit(val id: String, val at: Long)
internal data class MemoryProposals(val memories: List<BrowsingMemory>, val origins: Map<String, MemoryOrigin>)
