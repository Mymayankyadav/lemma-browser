// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** The owner's existing Personal rows, captured without starting a session or choosing a tab. */
internal data class ReadingPlacement(
    val group: TabGroup,
    val members: List<ManualTab>,
    val away: List<StoredAway<ManualTab>>,
    val storedGroup: StoredAway<TabGroup>?,
    val open: List<ManualTab>,
    val selected: String?,
) {
    fun fits(ask: ReadQuestion, chosen: List<ReadingTarget>): Boolean {
        if (ask.afterwards == "close") return true
        val ids = chosen.mapTo(mutableSetOf()) { it.handle }
        return ask.afterwards == "keep" && open.size + away.count { it.value.id in ids } <= MAX_TABS
    }

    /** Only attempted, previously put-away pages can change placement. No new page is inserted. */
    fun afterwards(tabs: ManualTabs, ask: ReadQuestion, rows: List<PageFinding>): Set<String>? {
        if (tabs.switchPending || tabs.snapshot.readingPlacement(group.id) != this || !ask.valid() ||
            rows.size !in 1..5 || rows.distinctBy { it.page.handle }.size != rows.size ||
            rows.any { row -> !row.page.personal ||
                members.none { it.id == row.page.handle && it.address == row.page.address } }) return null
        if (ask.afterwards == "close") return emptySet()
        val tried = rows.filterNot { it.state == "skipped" }.mapTo(mutableSetOf()) { it.page.handle }
        val returning = away.mapNotNullTo(mutableSetOf()) { it.value.id.takeIf(tried::contains) }
        if (returning.isEmpty()) return emptySet()
        return returning.takeIf { tabs.bringBack(it) }
    }
}

/** Called only with a specific group selected by the owner. Passive label pickers remain live-only. */
internal fun TabSnapshot.readingPlacement(id: String): ReadingPlacement? {
    if (switchRecovery != null) return null
    val group = allGroups().singleOrNull { it.id == id } ?: return null
    val members = allPages().filter { it.groupId == id }
    if (members.isEmpty() || members.distinctBy { it.id }.size != members.size) return null
    val away = parked.filter { it.value.groupId == id }
    val hidden = parkedGroups.singleOrNull { it.value.id == id }
    if (hidden != null && away.size != members.size) return null
    return ReadingPlacement(group, members, away, hidden, tabs, selected)
}
