// SPDX-License-Identifier: MPL-2.0
@file:JvmName("HistorySearch")

package org.lemma.browser.shell.history

import org.lemma.browser.shell.features.geckoWebAddress
import java.net.URI

/** Search the stored ASCII address as well as the owner's original title/search text. */
internal fun addressText(text: String): String = canonicalSearchAddress(text) { geckoWebAddress(it) }

internal fun canonicalSearchAddress(text: String, canonicalize: (String) -> URI?): String {
    if (text.all { it.code < 128 }) return text
    val hasScheme = text.contains("://")
    val address = canonicalize(if (hasScheme) text else "https://$text")?.toASCIIString() ?: return text
    return if (hasScheme) address else address.removePrefix("https://")
}
