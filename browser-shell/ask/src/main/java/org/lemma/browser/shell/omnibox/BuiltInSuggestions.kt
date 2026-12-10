// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.NATIVE_NEW_TAB_ADDRESS
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.webAddress
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

internal sealed interface OmniboxClipboard {
    data class Text(val value: String) : OmniboxClipboard
    data object Image : OmniboxClipboard
}

internal const val SENSITIVE_CLIP_EXTRA = "android.content.extra.IS_SENSITIVE"

internal fun ClipboardManager.hasOmniboxPasteText(): Boolean = try {
    primaryClipDescription?.hasMimeType("text/*") == true
} catch (_: SecurityException) {
    false
}

internal fun ClipboardManager.readOmniboxClipboard(explicitPaste: Boolean = false): OmniboxClipboard? = try {
    val description = primaryClipDescription
    when {
        description == null || !canReadOmniboxClip(description, explicitPaste) -> null
        description.hasMimeType("image/*") -> OmniboxClipboard.Image
        description.hasMimeType("text/*") -> primaryClip?.takeIf {
            it.itemCount > 0 && canReadOmniboxClip(it.description, explicitPaste)
        }?.getItemAt(0)?.text
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 2000 }?.let { OmniboxClipboard.Text(it) }
        else -> null
    }
} catch (_: SecurityException) {
    null
}

private fun canReadOmniboxClip(description: ClipDescription, explicitPaste: Boolean): Boolean =
    explicitPaste || description.extras?.getBoolean(SENSITIVE_CLIP_EXTRA) != true

// The host supplies this optional manifest permission. Check it before calling either API.
@SuppressLint("MissingPermission")
internal fun Context.omniboxOnline(): Boolean {
    if (checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) return true
    return try {
        val manager = getSystemService(ConnectivityManager::class.java)
        manager == null || manager.getNetworkCapabilities(manager.activeNetwork)
            ?.let { hasValidatedInternet(it::hasCapability) } == true
    } catch (_: SecurityException) {
        true
    }
}

internal fun hasValidatedInternet(hasCapability: (Int) -> Boolean): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

internal class ClipboardSuggestions(
    private val clipboard: OmniboxClipboard?,
    private val linkLabel: String,
    private val textLabel: String,
    private val imageLabel: String?,
) : SuggestionProvider {
    override val id = "clipboard"
    override val scope = SuggestionScope.CLIPBOARD

    override suspend fun suggest(query: String, limit: Int): List<Suggestion> {
        if (limit < 1) return emptyList()
        val row = when (val content = clipboard) {
            is OmniboxClipboard.Text -> {
                if (query.isNotEmpty() && !content.value.contains(query, ignoreCase = true)) return emptyList()
                when (val input = addressBarInput(content.value)) {
                    is AddressBarInput.Web -> Suggestion(id, linkLabel, SuggestionAction.Navigate(input.address), input.address)
                    is AddressBarInput.Ask -> Suggestion(id, textLabel, SuggestionAction.Search(input.question), input.question)
                    else -> null
                }
            }
            OmniboxClipboard.Image -> imageLabel?.takeIf { query.isEmpty() }
                ?.let { Suggestion(id, it, SuggestionAction.SearchImage) }
            null -> null
        }
        return listOfNotNull(row)
    }
}

internal class TabSuggestions(private val tabs: List<OmniboxTab>, private val privateMode: Boolean) : SuggestionProvider {
    override val id = "open-tabs"
    override val scope = SuggestionScope.TABS

    override suspend fun suggest(query: String, limit: Int): List<Suggestion> {
        val target = (addressBarInput(query, navigateSingleLabel = query.none(Char::isWhitespace)) as? AddressBarInput.Web)
            ?.address?.let(::tabMatchAddress)
        return tabs.asSequence()
            .filter { it.privateMode == privateMode }
            .mapNotNull { tab ->
                val address = tab.address?.takeUnless { it == NATIVE_NEW_TAB_ADDRESS }
                if (address != null && webAddress(address) == null) return@mapNotNull null
                val title = tab.title.ifBlank { address ?: return@mapNotNull null }
                val match = localMatch(query, title, address.orEmpty())
                val score = if (target != null && address?.let(::tabMatchAddress) == target) {
                    maxOf(match ?: 0.0, 0.95)
                } else {
                    match ?: return@mapNotNull null
                }
                Suggestion(tab.id, title, SuggestionAction.SwitchTab(tab.id, address), address, score)
            }
            .sortedByDescending(Suggestion::score)
            .take(limit.coerceAtLeast(0))
            .toList()
    }
}

internal class RoomSuggestions(private val history: HistoryStore, private val bookmarks: Boolean) : SuggestionProvider {
    override val id = if (bookmarks) "bookmarks" else "history"
    override val scope = if (bookmarks) SuggestionScope.BOOKMARKS else SuggestionScope.HISTORY

    override suspend fun suggest(query: String, limit: Int): List<Suggestion> {
        if (limit <= 0) return emptyList()
        val cap = limit.coerceAtMost(24) * 4
        return suspendCoroutine { continuation ->
            history.query({
                if (bookmarks) {
                    this.bookmarks(query, cap).mapNotNull { saved -> row(query, saved.address, saved.title, saved.savedAt) }
                } else {
                    this.suggest(query, cap).mapNotNull { visit -> row(query, visit.address, visit.title, visit.visitedAt) }
                }.sortedByDescending(Suggestion::score).take(limit)
            }) { continuation.resume(it.getOrDefault(emptyList())) }
        }
    }

    private fun row(query: String, address: String, title: String, date: Long): Suggestion? =
        localMatch(query, title, address)?.takeIf { webAddress(address) != null }?.let { score ->
            Suggestion(address, title.ifBlank { address }, SuggestionAction.Navigate(address), address, score, date)
        }
}

private fun localMatch(query: String, title: String, address: String): Double? {
    val withoutScheme = address.substringAfter("://")
    return when {
        query.isEmpty() -> 0.0
        title.equals(query, ignoreCase = true) -> 1.0
        address.equals(query, ignoreCase = true) || withoutScheme.equals(query, ignoreCase = true) -> 0.95
        address.startsWith(query, ignoreCase = true) || withoutScheme.startsWith(query, ignoreCase = true) -> 0.85
        title.startsWith(query, ignoreCase = true) -> 0.8
        title.contains(query, ignoreCase = true) || address.contains(query, ignoreCase = true) -> 0.55
        else -> null
    }
}

internal class SearchEngineSuggestions(
    private val engine: BrowserSearchEngine,
    private val enabled: () -> Boolean,
    private val fetch: (String, Int) -> List<String> = ::fetchWebSuggestions,
) : SuggestionProvider {
    override val id = "web"
    override val scope = SuggestionScope.WEB

    override suspend fun suggest(query: String, limit: Int): List<Suggestion> {
        if (limit <= 0 || !maySendWebSuggestion(query) || !enabled()) return emptyList()
        val address = engine.suggestionAddress(query) ?: return emptyList()
        val cancellation = coroutineContext[SuggestionCancellation]
        return suspendCoroutine { continuation ->
            try {
                webWorkers.execute {
                    val rows = runCatching {
                        if (cancellation?.cancelled == true || !enabled()) emptyList() else
                        fetch(address, limit).asSequence().map(String::trim)
                            .filter { it.isNotEmpty() && addressBarInput(it) !is AddressBarInput.Invalid }
                            .distinct().take(limit).map { Suggestion(it, it, SuggestionAction.Search(it)) }.toList()
                    }.getOrDefault(emptyList())
                    continuation.resume(rows)
                }
            } catch (_: RejectedExecutionException) {
                continuation.resume(emptyList())
            }
        }
    }
}

private val webWorkers = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, SynchronousQueue()) { work ->
    Thread(work, "lemma-search-suggestions").apply { isDaemon = true }
}

private fun fetchWebSuggestions(address: String, limit: Int): List<String> {
    val connection = URI(address).toURL().openConnection() as HttpURLConnection
    connection.connectTimeout = 300
    connection.readTimeout = 300
    connection.instanceFollowRedirects = false
    connection.useCaches = false
    connection.setRequestProperty("Accept", "application/json")
    connection.setRequestProperty("Cache-Control", "no-store")
    try {
        if (connection.responseCode !in 200..299) return emptyList()
        val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val result = StringBuilder()
            val buffer = CharArray(4096)
            while (true) {
                val count = reader.read(buffer)
                if (count == -1) break
                if (result.length + count > 32_768) throw IOException("Suggestion response too large")
                result.append(buffer, 0, count)
            }
            result.toString()
        }
        return parseWebSuggestions(response, limit)
    } finally {
        connection.disconnect()
    }
}

internal fun parseWebSuggestions(response: String, limit: Int): List<String> {
    val result = JSONArray(response)
    val openSearch = result.optJSONArray(1)
    val values = openSearch ?: result
    return (0 until values.length()).asSequence().mapNotNull { index ->
        if (openSearch != null) values.opt(index) as? String else values.optJSONObject(index)?.opt("phrase") as? String
    }.map(String::trim)
        .filter { it.isNotEmpty() && addressBarInput(it) !is AddressBarInput.Invalid }
        .distinct()
        .take(limit.coerceAtLeast(0)).toList()
}
