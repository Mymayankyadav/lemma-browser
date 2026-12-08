// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.lemma.browser.shell.webAddress
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

internal object MiniFaviconPolicy {
    const val MAX_BYTES = 256 * 1024
    const val MAX_REDIRECTS = 2
    private const val MAX_ICON_URL = 2_048
    private val imageTypes = setOf(
        "image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp",
        "image/x-icon", "image/vnd.microsoft.icon", "image/ico", "image/icon", "image/x-ico",
    )
    val accept = imageTypes.joinToString(", ")

    fun defaultIcon(address: String): URI? = webAddress(address)?.let(::origin)?.resolve("/favicon.ico")

    fun manifestIcon(address: String, source: String, type: String): URI? {
        if (type.isNotBlank() && mimeType(type) !in imageTypes) return null
        val pageOrigin = webAddress(address)?.let(::origin) ?: return null
        val candidate = source.takeIf { it.length in 1..MAX_ICON_URL }?.let(::webAddress) ?: return null
        return sameOriginIcon(pageOrigin, candidate)
    }

    fun redirect(from: URI, location: String?): URI? {
        val pageOrigin = origin(from) ?: return null
        val target = location?.trim()?.takeIf { it.length in 1..MAX_ICON_URL } ?: return null
        val candidate = try { from.resolve(URI(target)) } catch (_: URISyntaxException) { return null }
        return sameOriginIcon(pageOrigin, candidate)
    }

    fun allowsContentType(type: String?): Boolean {
        val mime = type?.let(::mimeType).orEmpty()
        return mime.isEmpty() || mime == "application/octet-stream" || mime in imageTypes
    }

    private fun sameOriginIcon(pageOrigin: URI, candidate: URI): URI? {
        val valid = webAddress(candidate.toASCIIString()) ?: return null
        if (origin(valid) != pageOrigin || valid.rawFragment != null) return null
        val path = valid.rawPath.orEmpty().ifEmpty { "/" }
        val query = valid.rawQuery?.let { "?$it" }.orEmpty()
        val icon = pageOrigin.toASCIIString() + path + query
        return if (icon.length <= MAX_ICON_URL) URI.create(icon) else null
    }

    private fun origin(uri: URI): URI? {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = uri.port
        if ((scheme != "http" && scheme != "https") || uri.rawUserInfo != null || port == 0) return null
        val defaultPort = if (scheme == "https") 443 else 80
        return URI(scheme, null, host, if (port == defaultPort) -1 else port, null, null, null)
    }

    private fun mimeType(type: String): String = type.substringBefore(';').trim().lowercase(Locale.ROOT)
}

/** Shared by the tabs in a mini window. Misses expire sooner than decoded icons. */
internal class MiniFaviconCache<T : Any>(
    private val capacity: Int = 32,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Entry<T>(val value: T?, val expires: Long)

    private val entries = LinkedHashMap<URI, Entry<T>>(capacity, 0.75f, true)

    init { require(capacity > 0) }

    @Synchronized
    fun get(address: URI): Entry<T>? {
        val entry = entries[address] ?: return null
        if (entry.expires > nowMs()) return entry
        entries.remove(address)
        return null
    }

    @Synchronized
    fun put(address: URI, icon: T?) {
        val duration = if (icon == null) 60_000L else 600_000L
        entries[address] = Entry(icon, nowMs() + duration)
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun clear() = entries.clear()
}
