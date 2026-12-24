// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.util.Locale

/** The first folder, never the remaining path, query, fragment or form contents. */
internal data class PartScope private constructor(val site: String, val folder: String) {
    companion object {
        fun at(address: String?): PartScope? {
            val uri = toolUrl(address)?.normalize() ?: return null
            val host = siteKey(address)?.takeIf(String::isNotEmpty) ?: return null
            val scheme = uri.scheme.lowercase(Locale.ROOT)
            val port = uri.port.takeUnless { it == -1 || it == (if (scheme == "https") 443 else 80) }
            val folder = uri.rawPath.orEmpty().removePrefix("/").substringBefore('/', "")
            return PartScope(scheme + "://" + host + (port?.let { ":" + it } ?: ""), folder)
        }

        private val step = Regex("""(@?)[A-Z]{1,16}:(\d{1,5}):(\d{1,5})""")

        fun valid(path: String): Boolean {
            if (path.length !in 1..150) return false
            val segments = path.split('/')
            if (segments.size > 5) return false
            return segments.withIndex().all { (i, part) ->
                val groups = step.matchEntire(part)?.groupValues ?: return false
                (groups[1].isEmpty() || i == 0 && segments.size == 5) &&
                    groups[2].toInt() < groups[3].toInt()
            }
        }
    }
}

/** One private page, including reloads. No database, cross-tab lookup or process cache. */
internal class PageParts {
    private val paths = mutableMapOf<PartScope, MutableSet<String>>()

    fun onPage(scope: PartScope) = paths[scope]?.toList().orEmpty()

    fun count(site: String) = paths.entries.sumOf { (scope, items) -> if (scope.site == site) items.size else 0 }

    fun set(scope: PartScope, path: String, hide: Boolean) {
        require(PartScope.valid(path))
        if (hide) paths.getOrPut(scope, ::mutableSetOf).add(path) else paths[scope]?.remove(path)
    }

    fun bringBack(site: String) {
        paths.keys.removeAll { it.site == site }
    }

    fun close() = paths.clear()
}

internal data class HiddenBox(
    val path: String,
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val more: Boolean, val less: Boolean,
) {
    fun valid() = PartScope.valid(path) && listOf(left, top, right, bottom).all { it.isFinite() } &&
        left < right && top < bottom && left < 1 && top < 1 && right > 0 && bottom > 0
}
