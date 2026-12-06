// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.icu.text.IDNA
import org.lemma.browser.shell.webAddress
import java.net.URI
import java.net.URISyntaxException

internal fun isHttpScheme(scheme: String?): Boolean =
    scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)

/** Gecko reports display URLs. Canonicalize a Unicode host before applying the shell's URL checks. */
internal fun geckoWebAddress(location: String, encodeHost: (String) -> String? = ::encodeDisplayHost): URI? {
    webAddress(location)?.let { return it }
    val uri = try { URI(location) } catch (_: URISyntaxException) { return null }
    val scheme = uri.scheme?.takeIf(::isHttpScheme) ?: return null
    val authority = uri.rawAuthority?.takeUnless { '@' in it } ?: return null
    val displayHost = authority.substringBefore(':')
    if (displayHost.all { it.code < 128 }) return null
    val asciiHost = encodeHost(displayHost) ?: return null
    val hostStart = scheme.length + 3
    return webAddress(location.replaceRange(hostStart, hostStart + displayHost.length, asciiHost))
}

private val idna by lazy {
    IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII or IDNA.USE_STD3_RULES or IDNA.CHECK_BIDI or IDNA.CHECK_CONTEXTJ)
}

private fun encodeDisplayHost(host: String): String? {
    val info = IDNA.Info()
    val ascii = idna.nameToASCII(host, StringBuilder(), info)
    return ascii.toString().takeUnless { info.hasErrors() }
}
