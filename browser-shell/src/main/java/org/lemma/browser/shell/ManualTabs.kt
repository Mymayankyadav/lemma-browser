// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.util.UUID

internal const val MAX_TABS = 24

// A reserved .invalid address gives new native homes a distinct v1-store representation.
// Existing empty addresses keep their original meaning: restore the host's start page.
internal const val NATIVE_NEW_TAB_ADDRESS = "https://new-tab.lemma.invalid/"

internal fun manualTabStartAddress(tab: ManualTab, startPage: String): String? =
    if (tab.address == NATIVE_NEW_TAB_ADDRESS) null
    else (tab.address ?: startPage).takeUnless { it == "about:blank" }

internal data class ManualTab(val id: String, val address: String? = null)

internal data class TabSnapshot(val revision: Long, val tabs: List<ManualTab>, val selected: String?)

internal class ManualTabs(
    restored: TabSnapshot? = null,
    private val retainLastTab: Boolean,
    private val save: (previous: TabSnapshot, next: TabSnapshot) -> Unit = { _, _ -> },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    var snapshot: TabSnapshot = restored ?: fresh(0L)
        private set

    fun initialize() {
        if (snapshot.revision == 0L) commit(snapshot.tabs, snapshot.selected)
    }

    fun open(nativeHome: Boolean = false) {
        if (snapshot.tabs.size >= MAX_TABS) return
        val tab = ManualTab(newId(), NATIVE_NEW_TAB_ADDRESS.takeIf { nativeHome })
        val ordered = snapshot.tabs.toMutableList()
        val index = ordered.indexOfFirst { it.id == snapshot.selected }
        ordered.add(index + 1, tab)
        commit(ordered, tab.id)
    }

    fun select(id: String) {
        if (id != snapshot.selected && snapshot.tabs.any { it.id == id }) commit(snapshot.tabs, id)
    }

    fun selectAdjacent(direction: Int) {
        if (direction != -1 && direction != 1) return
        val index = snapshot.tabs.indexOfFirst { it.id == snapshot.selected }
        if (index < 0) return
        snapshot.tabs.getOrNull(index + direction)?.let { select(it.id) }
    }

    fun close(id: String) {
        val index = snapshot.tabs.indexOfFirst { it.id == id }
        if (index < 0) return
        val remaining = snapshot.tabs.toMutableList().apply { removeAt(index) }
        if (remaining.isEmpty() && retainLastTab) {
            val replacement = fresh(snapshot.revision)
            commit(replacement.tabs, replacement.selected)
            return
        }
        val selection = if (snapshot.selected == id) {
            remaining.getOrNull(minOf(index, remaining.lastIndex))?.id
        } else {
            snapshot.selected
        }
        commit(remaining, selection)
    }

    fun remember(id: String, address: String?) {
        val tab = snapshot.tabs.firstOrNull { it.id == id } ?: return
        if (tab.address == address) return
        commit(snapshot.tabs.map { if (it.id == id) tab.copy(address = address) else it }, snapshot.selected)
    }

    private fun commit(tabs: List<ManualTab>, selected: String?) {
        val next = TabSnapshot(Math.addExact(snapshot.revision, 1), tabs, selected)
        save(snapshot, next)
        snapshot = next
    }

    private fun fresh(revision: Long): TabSnapshot {
        val tab = ManualTab(newId())
        return TabSnapshot(revision, listOf(tab), tab.id)
    }
}
