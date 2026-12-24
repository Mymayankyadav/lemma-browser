// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** Only opaque tab references are kept here. A window's live labels never enter the layout. */
internal class LinePageRows(private val now: () -> Long) {
    data class Item(val ref: String, val group: String?)
    data class Row(val group: String?, val refs: List<String>, val tall: Boolean)
    private var initial = emptyList<Row>()
    private var last = emptySet<String>()
    private var columns = 0
    private val blockUntil = mutableMapOf<String, Long>()

    fun reset() {
        initial = emptyList()
        last = emptySet()
        blockUntil.clear()
    }

    fun render(items: List<Item>, count: Int): List<Row> {
        require(count > 0)
        val live = items.associate { it.ref to it.group }
        val before = initial.flatMap { row -> row.refs.map { it to row.group } }.toMap()
        if (columns != count || items.any { it.ref !in before || before[it.ref] != it.group }) {
            reset()
            columns = count
            val groups = items.filter { it.group != null }.groupBy(Item::group)
            val emitted = mutableSetOf<String>()
            val ordered = items.flatMap { item ->
                when {
                    item.group == null -> listOf(item)
                    emitted.add(item.group) -> groups.getValue(item.group)
                    else -> emptyList()
                }
            }
            initial = buildList {
                var start = 0
                while (start < ordered.size) {
                    val group = ordered[start].group
                    var end = start + 1
                    while (end < ordered.size && ordered[end].group == group) end++
                    for (pages in ordered.subList(start, end).chunked(count)) {
                        add(Row(group, pages.map(Item::ref), pages.size > 1))
                    }
                    start = end
                }
            }
        }
        val at = now()
        blockUntil.entries.removeAll { it.value <= at || it.key !in live }
        val result = initial.mapNotNull { row ->
            val visible = row.refs.filter(live::containsKey)
            if (visible.isEmpty()) return@mapNotNull null
            if (row.tall && visible.size == 1 && row.refs.count { it in last } > 1) {
                blockUntil[visible.single()] = at + 500L
            }
            if (visible.size > 1) visible.forEach(blockUntil::remove)
            row.copy(refs = visible)
        }
        last = live.keys
        return result
    }

    fun mayOpen(ref: String): Boolean = ref in last && now() >= (blockUntil[ref] ?: Long.MIN_VALUE)
}

internal fun nextLineGroupColour(groups: List<TabGroup>): TabGroupColour {
    val colours = listOf(TabGroupColour.TEAL, TabGroupColour.ORANGE, TabGroupColour.PURPLE,
        TabGroupColour.BLUE, TabGroupColour.GREEN, TabGroupColour.YELLOW)
    val usage = groups.groupingBy {
        when (it.colour) {
            TabGroupColour.GREY -> TabGroupColour.TEAL
            TabGroupColour.PINK -> TabGroupColour.PURPLE
            else -> it.colour
        }
    }.eachCount()
    return colours.minBy { usage[it] ?: 0 }
}

internal fun lineTabOrder(snapshot: TabSnapshot): List<ManualTab> = snapshot.tabs.sortedWith(
    compareByDescending<ManualTab> { it.id == snapshot.selected }.thenByDescending { it.lastTouchedAt },
)

/** The task is a single non-draggable card, independent of the number of Personal pages it owns. */
internal const val TASK_SLOT = "#owner-task"

internal fun List<LinePageRows.Row>.withTask(selected: String?, columns: Int): List<LinePageRows.Row> {
    if (selected == null || none { selected in it.refs }) return this
    return flatMap { row ->
        if (selected !in row.refs) return@flatMap listOf(row)
        val refs = row.refs.toMutableList().apply { add(indexOf(selected) + 1, TASK_SLOT) }
        refs.chunked(columns).map { section ->
            LinePageRows.Row(row.group, section, section.size > 1)
        }
    }
}
