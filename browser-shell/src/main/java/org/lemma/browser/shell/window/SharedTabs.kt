// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.os.Parcel
import org.lemma.browser.core.MAX_SHOWN_TITLE
import org.lemma.browser.shell.MAX_TABS
import org.lemma.browser.shell.profiles.validNativeTabRef

/**
 * B60: one tab of the other window, as a tile needs it. No address, site icon, time or picture exists here.
 * [title] is null while Private is locked. It lives in memory only, and it is never printed.
 */
internal class SharedTab(val key: SharedTabKey, val number: Int, val title: String?) {
    fun sameAs(other: SharedTab) = key == other.key && number == other.number && title == other.title
    override fun toString() = "SharedTab"
}

/** The other window's tabs, and the last order in which both kinds stood in the shared list. */
internal class SharedTabs(val locked: Boolean, val tabs: List<SharedTab>, val order: List<String>) {
    val named: Boolean get() = tabs.any { it.title != null }

    fun withoutTitles(): SharedTabs =
        if (!named) this else SharedTabs(locked, tabs.map { SharedTab(it.key, it.number, null) }, order)

    fun sameAs(other: SharedTabs?) = other != null && locked == other.locked && order == other.order &&
        tabs.size == other.tabs.size && tabs.indices.all { tabs[it].sameAs(other.tabs[it]) }

    override fun toString() = "SharedTabs"

    companion object {
        /** Titles need both: the window in front asks for them, and the tabs are not locked. */
        fun of(keys: List<SharedTabKey>, locked: Boolean, asked: Boolean, order: List<String>,
            title: (SharedTabKey) -> String?): SharedTabs = SharedTabs(locked, keys.take(MAX_TABS).mapIndexed { index, key ->
            SharedTab(key, index + 1, if (asked && !locked) title(key) else null)
        }, order.take(MAX_ORDER))
    }
}

private const val MAX_ORDER = 4 * MAX_TABS

/**
 * Where both kinds of tabs stand in the one list, the same from either window. A tab keeps its place when it changes
 * profile, because its reference stays the same. Each window's own order wins among its own tabs. A new tab stands
 * after the tab that opened it, else after its neighbour, else at the end.
 */
internal fun mergeTabOrder(previous: List<String>, personal: List<String>, private: List<String>,
    opener: (String) -> String? = { null }): List<String> {
    val lists = personal.distinct().let { first -> listOf(first, private.distinct() - first.toSet()) }
    val order = previous.distinct().filter { ref -> lists.any { ref in it } }.toMutableList()
    for (list in lists) list.forEachIndexed { index, ref ->
        if (ref in order) return@forEachIndexed
        val before = opener(ref)?.takeIf { it in order } ?: list.getOrNull(index - 1)
        val after = list.drop(index + 1).firstOrNull { it in order }
        when {
            before != null -> order.add(order.indexOf(before) + 1, ref)
            after != null -> order.add(order.indexOf(after), ref)
            else -> order.add(ref)
        }
    }
    val next = lists.map { it.iterator() }
    return order.map { ref -> next[if (ref in lists[0]) 0 else 1].next() }
}

/** A window's own blocks (a tab, or a group with its tabs) stay whole and in order. The others stand between them. */
internal fun <T> placeBetween(order: List<String>, blocks: List<Pair<Set<String>, T>>, others: Map<String, T>): List<T> = buildList {
    var next = 0
    for (ref in order) {
        others[ref]?.let(::add)
        val block = blocks.indexOfFirst { ref in it.first }
        while (next <= block) add(blocks[next++].second)
    }
    while (next < blocks.size) add(blocks[next++].second)
}

internal fun Parcel.writeSharedTabs(shared: SharedTabs) {
    writeInt(if (shared.locked) 1 else 0)
    writeInt(shared.tabs.size)
    shared.tabs.forEach {
        writeTabKey(it.key)
        writeInt(it.number)
        writeString(it.title)
    }
    writeInt(shared.order.size)
    shared.order.forEach(::writeString)
}

internal fun Parcel.readSharedTabs(): SharedTabs? {
    val locked = readInt().takeIf { it in 0..1 } ?: return null
    val count = readInt().takeIf { it in 0..MAX_TABS } ?: return null
    val tabs = List(count) {
        val key = readTabKey() ?: return null
        val number = readInt().takeIf { it in 1..MAX_TABS } ?: return null
        val title = readString()
        if (title != null && (locked == 1 || title.isEmpty() || title.length > MAX_SHOWN_TITLE)) return null
        SharedTab(key, number, title)
    }
    val size = readInt().takeIf { it in 0..MAX_ORDER } ?: return null
    val order = List(size) { readString()?.takeIf(::validNativeTabRef) ?: return null }
    return SharedTabs(locked == 1, tabs, order)
}
