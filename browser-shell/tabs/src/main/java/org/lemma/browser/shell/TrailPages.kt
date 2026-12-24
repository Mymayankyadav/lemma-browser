// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.chrome.NavigationState
import org.lemma.browser.shell.omnibox.BrowserSearchEngine

/** A proposal from the Back list. No session is created, selected or navigated here. */
internal class TrailPages private constructor(private val pages: List<ManualTab>) {
    val size: Int get() = pages.size
    val nameSuggestion: String? get() = if (size <= MAX_TABS) TabSorting.names(pages).firstOrNull() else null

    /** Return one complete candidate for ManualTabs to commit, or leave the old snapshot alone. */
    fun append(
        before: TabSnapshot,
        name: String,
        colour: TabGroupColour,
        at: Long,
        newId: () -> String,
    ): TabSnapshot? {
        val label = name.trim().take(120).trimEnd()
        if (label.isEmpty() || before.tabs.size + size > MAX_TABS) return null
        val used = before.tabs.mapTo(mutableSetOf()) { it.id }
        before.parked.mapTo(used) { it.value.id }
        before.groups.mapTo(used) { it.id }
        before.parkedGroups.mapTo(used) { it.value.id }
        fun fresh() = newId().takeIf { it.isNotBlank() && used.add(it) }
        val existing = TabSorting.existingGroup(label, before.groups)
        val group = existing ?: TabGroup(fresh() ?: return null, label, colour, madeAt = at, fromTrail = true)
        val added = pages.map { page ->
            page.copy(id = fresh() ?: return null, groupId = group.id, lastTouchedAt = at)
        }
        return before.copy(
            tabs = before.tabs + added,
            groups = if (existing == null) before.groups + group else before.groups,
        )
    }

    companion object {
        /** NavigationState lists the closest entry first. Restore the original reading order,
         * including repeat visits. A search can predate a change of the selected engine. */
        fun prepare(
            entries: List<NavigationState.Entry>,
            privateMode: Boolean,
            customSearchUrl: String? = null,
        ): TrailPages? {
            if (privateMode) return null
            val pages = entries.asReversed().mapNotNull { entry ->
                if (entry.isHome || entry.address == NATIVE_NEW_TAB_ADDRESS) return@mapNotNull null
                val address = webAddress(entry.address)?.toASCIIString() ?: return@mapNotNull null
                if (BrowserSearchEngine.entries.any { it.searchTerms(address, customSearchUrl) != null })
                    return@mapNotNull null
                ManualTab(entry.index.toString(), address, entry.title.take(512))
            }
            return if (pages.isEmpty()) null else TrailPages(pages)
        }
    }
}

/** The sender label and time are for the live page only. They never enter the tab snapshot. */
internal class TrailSource(val label: String, val openedAt: Long)

/** One instance per Personal shell. The app label and the parent tab are different kinds of origin. */
internal class TrailOpener {
    private val unsafe = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]")
    private val sources = mutableMapOf<String, TrailSource>()

    var pending: CharSequence? = null
        set(value) {
            field = value?.toString()?.trim()?.takeIf {
                it.length in 1..120 && !unsafe.containsMatchIn(it) && "://" !in it
            }
        }

    /** A refused launch also consumes the pending label. The next link cannot inherit it. */
    fun consume(tabId: String?, privateMode: Boolean, at: Long) {
        val label = pending?.toString()
        pending = null
        if (privateMode || tabId.isNullOrBlank()) return
        sources.remove(tabId)
        if (label != null) sources[tabId] = TrailSource(label, at)
    }

    fun source(tabId: String, privateMode: Boolean): TrailSource? =
        if (privateMode) null else sources[tabId]

    fun prune(live: Set<String>) {
        sources.keys.retainAll(live)
    }

    fun clear() {
        pending = null
        sources.clear()
    }
}
