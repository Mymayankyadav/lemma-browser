// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Removes only named query parameters; never rebuilds or normalises an unchanged address. */
internal object CleanLink {
    private val tracking = setOf(
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "mc_cid", "mc_eid", "igshid",
        "ref_src", "ref_url", "_hsenc", "_hsmi", "mkt_tok", "yclid", "twclid", "ttclid", "li_fat_id", "vero_id",
    )

    fun withoutTracking(address: String): String {
        val uri = runCatching { URI(address) }.getOrNull() ?: return address
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.rawAuthority.isNullOrEmpty()) return address
        val query = uri.rawQuery ?: return address
        val parts = query.split('&')
        val retained = parts.filterNot { part ->
            val key = runCatching {
                URLDecoder.decode(part.substringBefore('='), Charsets.UTF_8.name()).lowercase(Locale.ROOT)
            }.getOrNull()
            key != null && (key.startsWith("utm_") || key in tracking)
        }
        if (retained.size == parts.size) return address
        val at = address.indexOf('?')
        val end = address.indexOf('#', at).takeIf { it >= 0 } ?: address.length
        val remaining = retained.joinToString("&")
        return address.substring(0, at) +
            (if (retained.all { it.isEmpty() }) "" else "?$remaining") + address.substring(end)
    }
}
