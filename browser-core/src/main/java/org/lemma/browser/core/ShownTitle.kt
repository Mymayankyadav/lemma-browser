// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import java.net.IDN
import java.net.URI

const val MAX_SHOWN_TITLE = 120

/** Marks that turn the order of the text after them. A tile says more than the title, and that part must stay as it is. */
private const val REORDERING = "\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069"

/**
 * B60: the page's own title for a tab tile. An address that stands in for a missing title is an address: null, so
 * that the tile says which tab it is by its number.
 */
fun shownTitle(title: String?, address: String?): String? {
    val text = title?.map { if (it.isISOControl() || it in REORDERING) ' ' else it }?.joinToString("")?.trim()
        ?.take(MAX_SHOWN_TITLE)?.dropLastWhile(Char::isHighSurrogate)?.trim()
    if (text.isNullOrEmpty() || "://" in text) return null
    fun plain(value: String) = value.substringAfter("://").removePrefix("www.").trimEnd('/').lowercase()
    fun ascii(host: String) = runCatching { IDN.toASCII(host) }.getOrDefault(host)
    val page = address?.let(::plain)?.takeIf { it.isNotEmpty() } ?: return text
    val host = address.let { runCatching { URI(it).host }.getOrNull() }?.let(::plain)
    val candidate = plain(text)
    val addressLike = candidate == page || (host != null && ascii(candidate.substringBefore('/')) == ascii(host)) ||
        (candidate.length > 3 && page.startsWith(candidate) && '.' in candidate)
    return text.takeUnless { addressLike }
}
