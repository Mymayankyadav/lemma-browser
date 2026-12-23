// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.text.Normalizer
import java.util.Locale

internal data class TabSortingGroup(val ids: List<String>, val nameSuggestions: List<String>)

internal data class TabGroupEdit(
    val before: TabSnapshot,
    val after: TabSnapshot,
    val created: Int,
    val reused: TabGroup?,
)

internal data class TabSortingDuplicate(val keepId: String, val closeIds: List<String>)

/** A proposal only. The owner applies groups and duplicate closures through the tab controller. */
internal data class TabSortingSuggestion(
    val examinedIds: List<String> = emptyList(),
    val groups: List<TabSortingGroup> = emptyList(),
    val duplicates: List<TabSortingDuplicate> = emptyList(),
)

/** Local title, opener and site comparisons. No page, history, account or network access. */
internal object TabSorting {
    fun existingGroup(name: String, groups: List<TabGroup>): TabGroup? {
        val target = key(name.trim())
        return groups.firstOrNull { key(it.name.trim()) == target }
    }

    fun suggest(
        tabs: List<ManualTab>,
        privateMode: Boolean,
        excludedIds: Set<String> = emptySet(),
        openerByTab: Map<String, String> = emptyMap(),
        selectedId: String? = null,
    ): TabSortingSuggestion {
        if (privateMode) return TabSortingSuggestion()
        val candidates = tabs.filter { it.groupId == null && it.id !in excludedIds }
        val words = candidates.map { titleWords(it.title) }
        val frequency = titleFrequency(words)
        val uncommon = words.map { title ->
            title.asSequence().map(Word::key).filter { word ->
                word.codePoints().filter(Character::isLetter).count() >= 4 &&
                    (frequency.getValue(word).toLong() * 5 <= candidates.size.toLong() * 2)
            }.toSet()
        }
        val parents = IntArray(candidates.size) { it }
        fun root(index: Int): Int {
            var current = index
            while (parents[current] != current) {
                parents[current] = parents[parents[current]]
                current = parents[current]
            }
            return current
        }
        val hosts = candidates.map(::site)
        for (first in candidates.indices) {
            for (second in first + 1 until candidates.size) {
                val a = candidates[first]
                val b = candidates[second]
                val opened = openerByTab[a.id] == b.id || openerByTab[b.id] == a.id
                val title = uncommon[first].any { it in uncommon[second] }
                val sameSite = hosts[first] != null && hosts[first] == hosts[second]
                if (opened || title || sameSite) parents[root(second)] = root(first)
            }
        }
        val members = linkedMapOf<Int, MutableList<ManualTab>>()
        candidates.forEachIndexed { index, tab -> members.getOrPut(root(index)) { mutableListOf() }.add(tab) }
        val groups = members.values.asSequence().filter { it.size > 1 }.take(6).map { group ->
            TabSortingGroup(group.map(ManualTab::id), names(group))
        }.toList()
        val duplicates = candidates.mapNotNull { tab -> duplicateAddress(tab)?.let { it to tab } }
            .groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }.map { copies ->
                // Input order breaks the last tie, keeping suggestions stable while the sheet is open.
                val keep = copies.maxWith(compareBy<ManualTab> { it.lastTouchedAt }
                    .thenBy { it.id == selectedId })
                TabSortingDuplicate(keep.id, copies.filter { it.id != keep.id }.map(ManualTab::id))
            }
        return TabSortingSuggestion(candidates.map(ManualTab::id), groups, duplicates)
    }

    /** At most one name from each rule, with equivalent names shown only once. */
    fun names(tabs: List<ManualTab>): List<String> {
        val words = tabs.map { titleWords(it.title) }
        val proposed = linkedMapOf<String, String>()
        fun offer(value: String?) {
            if (!value.isNullOrBlank()) proposed.putIfAbsent(key(value), value)
        }
        offer(longestSharedRun(words))
        val frequency = titleFrequency(words)
        val common = frequency.entries.filter { it.value >= 2 }.maxByOrNull { it.value }?.key
        if (common != null) offer(words.asSequence().flatten().first { it.key == common }.shown)
        val host = tabs.firstOrNull()?.let(::site)
        if (host != null && tabs.all { site(it) == host }) offer(host)
        return proposed.values.take(3)
    }

    private data class Word(val key: String, val shown: String)

    private val wordPattern = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:['’][\\p{L}\\p{M}\\p{N}]+)*")

    private fun key(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun titleWords(title: String): List<Word> =
        // ManualTabs remembers at most 512 characters; keep the same bound for restored titles.
        wordPattern.findAll(title.take(512)).map { Word(key(it.value), it.value) }.toList()

    private fun titleFrequency(titles: List<List<Word>>): Map<String, Int> = linkedMapOf<String, Int>().apply {
        for (title in titles) for (word in title.map(Word::key).distinct()) {
            this[word] = (this[word] ?: 0) + 1
        }
    }

    private fun site(tab: ManualTab): String? = tab.host?.lowercase(Locale.ROOT)

    private fun duplicateAddress(tab: ManualTab): String? =
        tab.address?.takeUnless { it == NATIVE_NEW_TAB_ADDRESS || webAddress(it) == null }?.substringBefore('#')

    private fun longestSharedRun(titles: List<List<Word>>): String? {
        var length = 0
        var titleIndex = 0
        var start = 0
        for (first in titles.indices) {
            val a = titles[first]
            for (second in first + 1 until titles.size) {
                val b = titles[second]
                var previous = IntArray(b.size + 1)
                for (left in a.indices) {
                    val next = IntArray(b.size + 1)
                    for (right in b.indices) {
                        if (a[left].key != b[right].key) continue
                        val shared = previous[right] + 1
                        next[right + 1] = shared
                        val begins = left - shared + 1
                        if (shared > length || (shared == length &&
                            (first < titleIndex || (first == titleIndex && begins < start)))) {
                            length = shared
                            titleIndex = first
                            start = begins
                        }
                    }
                    previous = next
                }
            }
        }
        return if (length == 0) null else titles[titleIndex].subList(start, start + length).joinToString(" ") { it.shown }
    }
}
