// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.net.URI
import java.net.URISyntaxException

private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

internal fun webAddress(location: String): URI? = try {
    URI(location).takeIf {
        (it.scheme.equals("https", ignoreCase = true) || it.scheme.equals("http", ignoreCase = true)) &&
            it.host != null && it.rawUserInfo == null && it.port in -1..65535
    }
} catch (_: URISyntaxException) {
    null
}

internal fun addressFromInput(input: String): String? {
    val text = input.trim()
    if (text.isEmpty()) return null
    return webAddress(if (schemePrefix.containsMatchIn(text)) text else "https://$text")?.toASCIIString()
}
