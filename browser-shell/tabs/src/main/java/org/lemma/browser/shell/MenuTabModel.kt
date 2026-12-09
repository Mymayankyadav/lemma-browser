// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.util.UUID

internal sealed interface MenuTabGroup {
    data class Existing(val id: String) : MenuTabGroup
    data class New(val name: String) : MenuTabGroup
}

/** Uses B29's insertion, grouping and selection rules without publishing an intermediate selection. */
internal class MenuTabModel(
    restored: TabSnapshot?,
    retainLastTab: Boolean,
    private val save: (TabSnapshot, TabSnapshot) -> Unit,
    private val now: () -> Long,
    startPage: String? = null,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private var inserting: ManualTab? = null
    private var stageRemainder: ((TabSnapshot) -> TabSnapshot)? = null
    val tabs = ManualTabs(restored, retainLastTab, ::persist, newId = { inserting?.id ?: newId() },
        now = { inserting?.lastTouchedAt ?: now() }, startPage = startPage)

    private fun persist(before: TabSnapshot, next: TabSnapshot) {
        if (inserting == null) {
            save(before, next)
        } else {
            // ManualTabs calls save *before* changing its live snapshot. Commit the complete
            // Personal edit here, once. Private never invokes this persistence callback.
            stageRemainder?.let { stage ->
                save(before, stage(next))
                stageRemainder = null
            }
        }
    }

    fun openBackground(address: String, group: MenuTabGroup? = null): String? {
        val before = tabs.snapshot
        val opener = before.selected ?: return null
        if (before.tabs.size >= MAX_TABS) return null
        if (group is MenuTabGroup.Existing && before.groups.none { it.id == group.id }) return null
        val tab = ManualTab(newId(), address, lastTouchedAt = now())
        val link = listOf(address)
        fun finish(model: ManualTabs) {
            val destination = when (group) {
                is MenuTabGroup.New -> {
                    val groupId = model.snapshot.groups.last().id
                    model.openAddresses(link)
                    groupId
                }
                is MenuTabGroup.Existing -> group.id
                null -> null
            }
            if (destination != null) model.addToGroup(listOf(tab.id), destination)
            model.select(opener)
        }
        inserting = tab
        stageRemainder = { first ->
            // The first edit provides B29's actual newly-created group ID, when applicable.
            val staged = ManualTabs(first, true, newId = { tab.id }, now = { tab.lastTouchedAt })
            finish(staged)
            staged.snapshot
        }
        try {
            if (group is MenuTabGroup.New) tabs.tabGroups.create(group.name, TabGroupColour.BLUE)
            else tabs.openAddresses(link)
            // Keep the switcher's live model, including its in-memory Undo token.
            finish(tabs)
            return tab.id
        } finally {
            stageRemainder = null
            inserting = null
        }
    }
}
