// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import java.text.Normalizer
import java.util.Locale
import org.lemma.browser.approvals.look.Way

/** Local-only path completion. A non-null result owns the input, even when no place matched. */
internal object LineWays {
    fun provider(line: String, privateMode: Boolean, ways: (() -> List<Way>)?): (() -> List<Way>)? =
        if (!privateMode && line.startsWith('/')) ways else null

    data class Found(
        val rows: List<Way> = emptyList(),
        val best: Way? = null,
        val opens: Way? = null,
        val runs: String? = null,
        val words: List<String> = emptyList(),
    )

    private val accents = Regex("[\u0300-\u036f]")
    private val separators = Regex("""[^\p{L}\p{M}\p{N}/]+""")
    private val command = Regex("""^/([a-z]+)(\s+\S?)""", RegexOption.IGNORE_CASE)
    private fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "")
        return Normalizer.normalize(decomposed, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            .replace("'", "").replace("’", "").replace("&", " and ").replace(separators, "-")
    }

    fun pathPart(name: String) = fold(name.replace('/', ' ')).trim('-').ifEmpty { "page" }

    fun ownPaths(ways: List<Way>): List<Way> {
        val paths = mutableSetOf<String>()
        return ways.map { way ->
            var path = way.path
            var counter = 2
            while (!paths.add(path)) path = "${way.path}-${counter++}"
            if (path == way.path) way else Way(path, way.name, way.to, way.sign, way.tone, way.also, way.seen)
        }
    }

    fun inside(table: List<Way>, path: String) = table.filter {
        it.path.startsWith("$path/") && !it.path.substring(path.length + 1).contains('/')
    }

    private fun begins(part: String, letters: String): Boolean {
        val wanted = letters.split('-')
        var at = 0
        for (word in part.split('-')) if (at < wanted.size && word.startsWith(wanted[at])) ++at
        return at == wanted.size
    }

    private fun fit(way: Way, wanted: List<String>): Int {
        val parts = way.path.drop(1).split('/')
        var from = 0
        for (letters in wanted.dropLast(1)) {
            while (from < parts.lastIndex && !begins(parts[from], letters)) ++from
            if (from >= parts.lastIndex) return 0
            ++from
        }
        return when {
            begins(parts.last(), wanted.last()) -> 2
            way.also.any { begins(it, wanted.last()) } -> 1
            else -> 0
        }
    }

    fun find(table: List<Way>, line: String, slashWords: List<String> = emptyList()): Found? {
        if (!line.startsWith('/')) return null
        val match = command.find(line)
        val name = match?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        if (name != null && name in slashWords) {
            if (match.groupValues[2].isNotBlank()) return null
            if (name != "read" && table.none { it.path.endsWith("/$name") }) return Found(words = listOf(name))
        }
        val typed = fold(line.drop(1)).trimEnd('-').trimStart('/')
        if (typed.isEmpty()) return Found(rows = inside(table, ""))
        val components = typed.split('/')
        val wanted = components.filterIndexed { i, part -> part.isNotEmpty() || i == components.lastIndex }
            .map { it.trimStart('-') }
        if (wanted.last().isEmpty()) {
            val parent = "/" + wanted.dropLast(1).joinToString("/")
            val place = table.firstOrNull { it.path == parent } ?: find(table, parent)?.best
            return Found(rows = if (place == null) emptyList() else inside(table, place.path), opens = place)
        }
        val exact = "/" + wanted.joinToString("/")
        val found = table.map { it to fit(it, wanted) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Way, Int>> { it.first.path == exact }
                .thenByDescending { it.second }.thenByDescending { it.first.seen ?: 0L }.thenBy { it.first.path.length })
            .take(12).map { it.first }
        val best = found.firstOrNull()
        val only = wanted.singleOrNull()
        val words = if (only == null) emptyList() else slashWords.filter { it.startsWith(only) }
        if (only == "read" && only in slashWords && best?.path?.endsWith("/read") != true) {
            return Found(found.asReversed(), runs = only, words = words - only)
        }
        return Found(found.drop(1).asReversed(), best, best, words = words)
    }

    fun table(places: List<Way>, tabs: List<OmniboxTab>): List<Way> {
        val current = tabs.mapNotNull { tab ->
            val address = tab.address?.takeIf { !tab.privateMode && it.startsWith("https://") } ?: return@mapNotNull null
            val host = runCatching { java.net.URI(address) }.getOrNull()?.takeIf { it.userInfo == null }?.host
                ?: return@mapNotNull null
            val title = tab.title.ifBlank { host }
            Way("/web/" + pathPart(title), title, address, "globe")
        }
        val first = places.indexOfFirst { it.to.startsWith("https://") }
        val native = places.filterNot { it.to.startsWith("https://") }.toMutableList()
        val web = native.indexOfFirst { it.path == "/web" }
        if (first >= 0 || web >= 0) native.addAll(if (first >= 0) first else web + 1, current)
        return ownPaths(native)
    }
}
