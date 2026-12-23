// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import org.lemma.browser.shell.history.HistoryEntry
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale

internal fun MemoryOrigin.Companion.from(visits: List<HistoryEntry>, now: Long): MemoryOrigin {
    require(visits.isNotEmpty())
    val pages = visits.distinctBy(HistoryEntry::address)
    val single = pages.singleOrNull()
    return MemoryOrigin(now, pages.size, single?.title, single?.address,
        visits.distinctBy(HistoryEntry::id).map { MemorySourceVisit(it.id, it.visitedAt, it.title, it.address) })
}

internal object MemorySignals {
    val weekMillis: Long = Duration.ofDays(7).toMillis()

    fun analyze(history: List<HistoryEntry>, categories: Set<MemoryCategory>, now: Long): List<BrowsingMemory> {
        return analyze(history, categories, now, null)
    }

    fun withOrigins(history: List<HistoryEntry>, categories: Set<MemoryCategory>, now: Long): MemoryProposals {
        val sources = mutableMapOf<String, MutableList<HistoryEntry>>()
        val memories = analyze(history, categories, now) { category, text, visit ->
            sources.getOrPut(memoryId(category, text)) { mutableListOf() }.add(visit)
        }
        return MemoryProposals(memories, memories.associate { it.id to MemoryOrigin.from(sources.getValue(it.id), now) })
    }

    private fun analyze(history: List<HistoryEntry>, categories: Set<MemoryCategory>, now: Long,
        source: ((MemoryCategory, String, HistoryEntry) -> Unit)?): List<BrowsingMemory> {
        val signals = mutableMapOf<MemoryCategory, MutableMap<String, Int>>()
        fun observe(category: MemoryCategory, text: String, visit: HistoryEntry) {
            if (category !in categories) return
            val counts = signals.getOrPut(category) { mutableMapOf() }
            counts[text] = (counts[text] ?: 0) + 1
            source?.invoke(category, text, visit)
        }
        for (visit in history) {
            if (visit.visitedAt !in (now - weekMillis)..now) continue
            val uri = runCatching { URI(visit.address) }.getOrNull() ?: continue
            if ((!uri.scheme.equals("http", ignoreCase = true) && !uri.scheme.equals("https", ignoreCase = true)) ||
                uri.rawUserInfo != null
            ) continue
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: continue
            sites[host]?.let { (site, category) -> observe(category, "Often visit $site", visit) }
            if ((host in searchHosts && uri.path == "/search") || (host == "duckduckgo.com" && uri.path in setOf("", "/"))) {
                val query = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("q=") }?.substringAfter('=')
                query?.let(::decodeQuery)?.let(::signalText)?.lowercase(Locale.ROOT)?.let {
                    observe(MemoryCategory.LEARNING, "Repeatedly search for $it", visit)
                }
            }
            if (host in videoHosts) videoSignal(host, uri.path.orEmpty(), visit.title)?.let { (category, text) ->
                observe(category, text, visit)
            }
        }
        return signals.flatMap { (category, counts) ->
            counts.entries.filter { it.value >= 2 }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(4).map { (text, _) -> BrowsingMemory(memoryId(category, text), category, text) }
        }.sortedWith(compareBy<BrowsingMemory> { it.category }.thenBy { it.text })
    }

    private fun videoSignal(host: String, path: String, pageTitle: String): Pair<MemoryCategory, String>? {
        val title = signalText(pageTitle.replace(videoBranding, ""))
        val channel = channelPaths.any(path::startsWith)
        val musicSite = host == "music.youtube.com"
        if (channel) {
            if (title == null) return null
            val topic = title.endsWith(" - Topic", ignoreCase = true)
            val display = if (topic) title.dropLast(8).trim() else title
            if (display.isBlank() || display.equals("YouTube", true)) return null
            return if (topic || musicSite) MemoryCategory.MUSIC to "Often listen to $display"
                else MemoryCategory.HOBBIES to "Often watch $display"
        }
        if (title == null || title.equals("YouTube", true) ||
            !(path == "/watch" || path.startsWith("/shorts/") || host == "youtu.be")
        ) return null
        val musicVideo = musicSite || musicTitle.containsMatchIn(title)
        if (musicVideo) {
            val artist = signalText(title.substringBefore(" - ")) ?: return null
            return MemoryCategory.MUSIC to "Often listen to $artist"
        }
        return MemoryCategory.HOBBIES to "Rewatch $title"
    }

    private fun signalText(raw: String): String? {
        val text = raw.replace(spaces, " ").trim()
        return text.takeIf { it.length in 3..90 && it.none(Char::isISOControl) &&
            it.none { ch -> Character.getType(ch) == Character.FORMAT.toInt() } &&
            !it.contains("://") && !it.contains('@') }
    }

    private fun decodeQuery(encoded: String): String? = try {
        URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun memoryId(category: MemoryCategory, text: String): String = MessageDigest.getInstance("SHA-256")
        .digest("${category.name}\n${text.lowercase(Locale.ROOT)}".toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

    private val spaces = Regex("\\s+")
    private val videoBranding = Regex(" - YouTube(?: Music)?$", RegexOption.IGNORE_CASE)
    private val musicTitle = Regex("official (music )?(video|audio)|lyrics video", RegexOption.IGNORE_CASE)
    private val channelPaths = listOf("/@", "/channel/", "/c/", "/user/")
    private val videoHosts = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
    private val searchHosts = setOf("google.com", "google.co.in", "google.co.uk", "bing.com")
    private val sites = mapOf(
        "allrecipes.com" to ("Allrecipes" to MemoryCategory.FOOD),
        "seriouseats.com" to ("Serious Eats" to MemoryCategory.FOOD),
        "khanacademy.org" to ("Khan Academy" to MemoryCategory.LEARNING),
        "en.wikipedia.org" to ("Wikipedia" to MemoryCategory.LEARNING),
        "developer.mozilla.org" to ("MDN" to MemoryCategory.LEARNING),
        "amazon.in" to ("Amazon" to MemoryCategory.SHOPPING),
        "flipkart.com" to ("Flipkart" to MemoryCategory.SHOPPING),
        "bbc.com" to ("BBC" to MemoryCategory.NEWS),
        "reuters.com" to ("Reuters" to MemoryCategory.NEWS),
        "instructables.com" to ("Instructables" to MemoryCategory.HOBBIES),
        "open.spotify.com" to ("Spotify" to MemoryCategory.MUSIC),
    )
}
