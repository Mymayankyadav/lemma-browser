// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import org.lemma.browser.shell.history.HistoryEntry
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale

internal object MemorySignals {
    val weekMillis: Long = Duration.ofDays(7).toMillis()

    fun analyze(history: List<HistoryEntry>, categories: Set<MemoryCategory>, now: Long): List<BrowsingMemory> {
        val signals = mutableMapOf<MemoryCategory, MutableMap<String, Int>>()
        val videoVisits = mutableMapOf<Pair<String, String>, Int>()
        fun observe(category: MemoryCategory, text: String) {
            if (category !in categories) return
            val counts = signals.getOrPut(category) { mutableMapOf() }
            counts[text] = (counts[text] ?: 0) + 1
        }
        for (visit in history) {
            if (visit.visitedAt !in (now - weekMillis)..now) continue
            val uri = runCatching { URI(visit.address) }.getOrNull() ?: continue
            if ((!uri.scheme.equals("http", ignoreCase = true) && !uri.scheme.equals("https", ignoreCase = true)) ||
                uri.rawUserInfo != null
            ) continue
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: continue
            sites[host]?.let { (site, category) -> observe(category, "Often visit $site") }
            if ((host in searchHosts && uri.path == "/search") || (host == "duckduckgo.com" && uri.path in setOf("", "/"))) {
                val query = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("q=") }?.substringAfter('=')
                query?.let(::decodeQuery)?.let(::signalText)?.lowercase(Locale.ROOT)?.let {
                    observe(MemoryCategory.LEARNING, "Repeatedly search for $it")
                }
            }
            if (host in videoHosts) videoSignal(host, uri.path.orEmpty(), visit.title)?.let { (category, text) ->
                if (text.startsWith("Rewatch ")) {
                    // A title describes the proposal; it does not identify the video being watched again.
                    val identity = videoIdentity(host, uri) ?: return@let
                    val key = identity to text
                    val count = (videoVisits[key] ?: 0) + 1
                    videoVisits[key] = count
                    if (count == 2) observe(category, text)
                    if (count >= 2) observe(category, text)
                } else observe(category, text)
            }
        }
        return signals.flatMap { (category, counts) ->
            counts.entries.filter { it.value >= 2 }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(4).map { (text, _) -> BrowsingMemory(memoryId(category, text), category, text) }
        }.sortedWith(compareBy<BrowsingMemory> { it.category }.thenBy { it.text })
    }

    private fun videoIdentity(host: String, uri: URI): String? {
        val path = uri.path.orEmpty()
        val id = when {
            host == "youtu.be" -> path.removePrefix("/").substringBefore('/')
            path.startsWith("/shorts/") -> path.removePrefix("/shorts/").substringBefore('/')
            path == "/watch" -> uri.rawQuery.orEmpty().split('&').filter { it.substringBefore('=') == "v" }
                .singleOrNull()?.substringAfter('=', "")?.let(::decodeQuery)
            else -> null
        }
        return id?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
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
