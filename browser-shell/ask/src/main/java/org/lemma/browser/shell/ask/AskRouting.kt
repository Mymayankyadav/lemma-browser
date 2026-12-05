// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import org.lemma.browser.shell.addressFromInput
import org.lemma.browser.shell.webAddress
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal sealed interface AddressBarInput {
    data object Empty : AddressBarInput
    data object Invalid : AddressBarInput
    data class Web(val address: String) : AddressBarInput
    data class Ask(val question: String) : AddressBarInput
}

internal fun addressBarInput(raw: String): AddressBarInput {
    val text = raw.trim()
    if (text.isEmpty()) return AddressBarInput.Empty
    val explicit = text.startsWith("https://", ignoreCase = true) || text.startsWith("http://", ignoreCase = true)
    val address = addressFromInput(text)?.let(::webAddress)
    val host = address?.host?.trimEnd('.').orEmpty()
    if (address != null && (explicit || '.' in host || ':' in host || host.equals("localhost", true) ||
            address.port != -1 || !address.rawPath.isNullOrEmpty() || !address.rawQuery.isNullOrEmpty() ||
            !address.rawFragment.isNullOrEmpty())
    ) {
        return AddressBarInput.Web(address.toASCIIString())
    }
    val addressLike = text.none(Char::isWhitespace) && schemePrefix.containsMatchIn(text)
    if (addressLike || forbiddenScheme.containsMatchIn(text) ||
        text.any { it.isISOControl() && it !in "\r\n\t" } || text.length > 2000 || containsCredentialAddress(text)
    ) {
        return AddressBarInput.Invalid
    }
    return AddressBarInput.Ask(text)
}

private fun containsCredentialAddress(text: String): Boolean {
    if (userInfoInUrl.containsMatchIn(text)) return true
    return text.splitToSequence(wordSeparator).any { word ->
        val authority = word.takeWhile { it !in "/?#" }
        val userInfo = authority.substringBefore('@', missingDelimiterValue = "")
        ':' in userInfo || userInfo.contains("%3a", ignoreCase = true)
    }
}

internal enum class AskProvider(private val entryPoint: String) {
    CLAUDE("https://claude.ai/new?q="),
    CHATGPT("https://chatgpt.com/?hints=search&q=");

    fun draft(question: String): String = entryPoint + URLEncoder
        .encode(question, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

private val forbiddenScheme = Regex("^(about|blob|content|data|file|intent|javascript|mailto|sms|tel):", RegexOption.IGNORE_CASE)
private val schemePrefix = Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE)
private val wordSeparator = Regex("[\\s\\p{Z}]+")
private val userInfoInUrl = Regex(
    """(?<![a-z0-9+./-])(?:[a-z][a-z0-9+.-]*:)?//[^\s\p{Z}/?#@]+@""",
    RegexOption.IGNORE_CASE,
)
