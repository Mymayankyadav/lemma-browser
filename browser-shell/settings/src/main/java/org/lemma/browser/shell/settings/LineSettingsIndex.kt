// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

/** One slot per catalog entry, including duplicate translated labels and host-provided rows. */
internal class LineSettingsIndex(catalog: List<SettingGroup>, sections: List<Section>, rest: String) {
    class Item(val group: String, val row: SettingRow, val title: String)
    class Section(val title: String, val more: Boolean, val labels: List<Pair<String, String>>)
    class Group(val title: String, val more: Boolean, val items: List<Item>)

    val groups: List<Group> = buildList {
        val remaining = catalog.flatMap { group -> group.rows.map { Item(group.title, it, it.title) } }.toMutableList()
        for (section in sections) {
            val items = section.labels.mapNotNull { (old, label) ->
                val index = remaining.indexOfFirst { it.row.title == old }
                if (index < 0) null else remaining.removeAt(index).let { Item(it.group, it.row, label) }
            }
            if (items.isNotEmpty()) add(Group(section.title, section.more, items))
        }
        if (remaining.isNotEmpty()) add(Group(rest, true, remaining))
    }

    fun listed(more: Boolean, phone: Boolean, addressLabels: Set<String>): List<Group> =
        groups.filter { it.more == more }.mapNotNull { group ->
            val items = group.items.filterNot { phone && it.row.title in addressLabels }
            if (items.isEmpty()) null else Group(group.title, group.more, items)
        }

    fun find(query: CharSequence): List<Group> {
        val search = SettingsSearch(query)
        return groups.mapNotNull { group ->
            val visible = group.items.filter { item ->
                val row = item.row
                search.matches(item.title, group.title, row.summary(), row.keywords + row.title + item.group)
            }
            if (visible.isEmpty()) null else Group(group.title, group.more, visible)
        }
    }
}
