// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import org.lemma.browser.shell.addressFromInput
import org.lemma.browser.shell.history.HistoryAddressVisits
import org.lemma.browser.shell.webAddress
import java.util.Locale

internal const val SHORTCUT_SLOT_COUNT = 8
internal const val SHORTCUT_NAME_LIMIT = 512
internal const val SHORTCUT_ADDRESS_LIMIT = 8192

internal data class NewTabShortcut(
    val name: String,
    val address: String,
    val pinnedPosition: Int? = null,
) {
    val site = checkNotNull(siteFor(address))
}

internal fun newShortcut(name: String, address: String): NewTabShortcut? {
    val label = name.trim().takeIf { it.length in 1..SHORTCUT_NAME_LIMIT } ?: return null
    val validated = addressFromInput(address)?.takeIf { it.length <= SHORTCUT_ADDRESS_LIMIT } ?: return null
    return NewTabShortcut(label, validated)
}

private fun siteFor(address: String): String? =
    webAddress(address)?.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.removePrefix("www.")

private val addressRank = compareByDescending<HistoryAddressVisits> { it.visits }
    .thenByDescending { it.latestVisit }
    .thenBy { it.address }

private class VisitedSite(first: HistoryAddressVisits) {
    var visits = first.visits
        private set
    var latestVisit = first.latestVisit
        private set
    var destination = first
        private set

    fun include(other: HistoryAddressVisits) {
        visits += other.visits
        latestVisit = maxOf(latestVisit, other.latestVisit)
        if (addressRank.compare(other, destination) < 0) destination = other
    }
}

/** Run on the history reader. Each host accumulates visits to all its pages. */
internal fun rankMostVisited(addresses: List<HistoryAddressVisits>): List<NewTabShortcut> {
    val sites = mutableMapOf<String, VisitedSite>()
    for (address in addresses) {
        val site = siteFor(address.address) ?: continue
        val previous = sites[site]
        if (previous == null) sites[site] = VisitedSite(address) else previous.include(address)
    }
    return sites.entries.sortedWith(
        compareByDescending<Map.Entry<String, VisitedSite>> { it.value.visits }
            .thenByDescending { it.value.latestVisit }
            .thenBy { it.key },
    ).map { (site, visits) -> NewTabShortcut(site, visits.destination.address) }
}

internal data class ShortcutState(
    val saved: List<NewTabShortcut> = emptyList(),
    val removedSites: Set<String> = emptySet(),
) {
    /** An edit or pin of a history tile makes it a saved shortcut. */
    fun save(shortcut: NewTabShortcut, replacing: NewTabShortcut? = null): ShortcutState? {
        val existing = saved.indexOfFirst { it.address == replacing?.address }
        if (existing == -1 && saved.size >= SHORTCUT_SLOT_COUNT) return null
        val slot = shortcut.pinnedPosition
        if (slot != null && slot !in 0 until SHORTCUT_SLOT_COUNT) return null
        if (saved.withIndex().any { (index, item) ->
            index != existing && (item.address == shortcut.address || slot != null && item.pinnedPosition == slot)
        }) return null

        val next = saved.toMutableList()
        if (existing == -1) next.add(shortcut) else next[existing] = shortcut
        val hidden = if (replacing == null) removedSites else removedSites + replacing.site
        return ShortcutState(next, hidden - shortcut.site)
    }

    fun remove(shortcut: NewTabShortcut) = copy(
        saved = saved.filterNot { it.address == shortcut.address },
        removedSites = removedSites + shortcut.site,
    )
}

/** Null entries preserve pinned positions and leave room for the Add shortcut control. */
internal fun shortcutGrid(
    privateMode: Boolean,
    mode: NewTabShortcutMode,
    state: ShortcutState,
    mostVisited: List<NewTabShortcut>,
): List<NewTabShortcut?> {
    if (privateMode || mode == NewTabShortcutMode.HIDE) return emptyList()

    val tiles = MutableList<NewTabShortcut?>(SHORTCUT_SLOT_COUNT) { null }
    val byPosition = state.saved.filter { it.pinnedPosition != null }
    for (shortcut in byPosition) tiles[checkNotNull(shortcut.pinnedPosition)] = shortcut

    val explicit = state.saved.filter { it.pinnedPosition == null }
    val hiddenSites = state.removedSites + state.saved.map { it.site }
    val defaults = if (mode == NewTabShortcutMode.MOST_VISITED) {
        mostVisited.asSequence().filterNot { it.site in hiddenSites }
    } else {
        emptySequence()
    }
    val unpinned = (explicit.asSequence() + defaults).iterator()
    for (index in tiles.indices) {
        if (tiles[index] == null && unpinned.hasNext()) tiles[index] = unpinned.next()
    }
    return tiles
}
