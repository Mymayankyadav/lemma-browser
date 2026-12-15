// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import org.lemma.browser.shell.features.geckoWebAddress
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal sealed interface AddressBarInput {
    data object Empty : AddressBarInput
    data object Invalid : AddressBarInput
    data class Web(val address: String) : AddressBarInput
    data class Ask(val question: String, val companion: Boolean = false) : AddressBarInput
}

internal enum class AskAction { COMPANION, ATTACHED, PROVIDERS }

internal fun askAction(input: AddressBarInput.Ask, attached: Boolean, installed: Boolean, canSend: Boolean): AskAction? = when {
    input.companion -> AskAction.COMPANION.takeIf { installed }
    attached -> AskAction.ATTACHED
    installed && canSend -> AskAction.COMPANION
    else -> AskAction.PROVIDERS
}

/** The Companion may offer an external draft only for the same text that qualifies for a provider choice. */
internal fun providerQuestion(raw: String, attached: Boolean, canSend: Boolean): String? {
    val input = addressBarInput(raw) as? AddressBarInput.Ask ?: return null
    return input.question.takeIf { askAction(input, attached, installed = true, canSend = canSend) == AskAction.PROVIDERS }
}

internal fun addressBarInput(
    raw: String,
    navigateSingleLabel: Boolean = false,
    canonicalize: (String) -> URI? = { geckoWebAddress(it) },
): AddressBarInput {
    val text = raw.trim()
    if (text.isEmpty()) return AddressBarInput.Empty
    if (text.equals("@ask", true) || text.take(4).equals("@ask", true) && text.getOrNull(4)?.isWhitespace() == true) {
        val question = text.drop(4).trim()
        return if (question.length <= 2000 && !containsCredentialAddress(question) &&
            question.none { it.isISOControl() && it !in "\r\n\t" }
        ) AddressBarInput.Ask(text, companion = true) else AddressBarInput.Invalid
    }
    val explicit = text.startsWith("https://", ignoreCase = true) || text.startsWith("http://", ignoreCase = true)
    val hasScheme = schemePrefix.containsMatchIn(text)
    val address = canonicalize(if (hasScheme) text else "https://$text")
    val host = address?.host.orEmpty()
    if (address != null && (explicit || '.' in host || ':' in host || host.equals("localhost", true) ||
            address.port != -1 || !address.rawPath.isNullOrEmpty() || !address.rawQuery.isNullOrEmpty() ||
            !address.rawFragment.isNullOrEmpty())
    ) {
        return AddressBarInput.Web(address.toASCIIString())
    }
    val addressLike = hasScheme && (navigateSingleLabel || text.none(Char::isWhitespace))
    if (addressLike || forbiddenScheme.containsMatchIn(text) ||
        text.any { it.isISOControl() && it !in "\r\n\t" } || text.length > 2000 || containsCredentialAddress(text)
    ) {
        return AddressBarInput.Invalid
    }
    if (navigateSingleLabel && address != null) return AddressBarInput.Web(address.toASCIIString())
    return AddressBarInput.Ask(text)
}

// Go accepts single-label hosts and keeps malformed addresses out of chat.
internal fun addressBarSubmission(raw: String): AddressBarInput {
    val input = addressBarInput(raw, navigateSingleLabel = true)
    if (input is AddressBarInput.Ask && !input.companion) {
        val prefix = input.question.takeWhile { !it.isWhitespace() }
        if (prefix.length < input.question.length && addressBarInput(prefix) is AddressBarInput.Web) {
            return AddressBarInput.Invalid
        }
    }
    return input
}

private fun containsCredentialAddress(text: String): Boolean {
    if (userInfoInUrl.containsMatchIn(text) || bareSpacedUserInfo.containsMatchIn(text)) return true
    return text.splitToSequence(wordSeparator).any { word ->
        val authority = word.takeWhile { it !in "/?#" }
        val userInfo = authority.substringBefore('@', missingDelimiterValue = "")
        ':' in userInfo || userInfo.contains("%3a", ignoreCase = true)
    }
}

internal enum class AskProvider(private val entryPoint: String) {
    CLAUDE("https://claude.ai/new?q="),
    CHATGPT("https://chatgpt.com/?prompt=");

    fun draft(question: String): String = entryPoint + URLEncoder
        .encode(question, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

private val forbiddenScheme = Regex("^(about|blob|content|data|file|intent|javascript|mailto|sms|tel):", RegexOption.IGNORE_CASE)
private val schemePrefix = Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE)
private val wordSeparator = Regex("[\\s\\p{Z}]+")
// Pasted passwords can contain a space before the authority's @ separator.
private val userInfoInUrl = Regex(
    """(?<![a-z0-9+./-])(?:[a-z][a-z0-9+.-]*:)?//(?:[^\s\p{Z}/?#@]+|[^/?#@\r\n]*(?::|%3a)[^/?#@\r\n]*)@""",
    RegexOption.IGNORE_CASE,
)
private val bareSpacedUserInfo = Regex(
    """^[^\s\p{Z}/?#@:]+(?::|%3a)[^\s\p{Z}/?#@][^/?#@\r\n]*@""",
    RegexOption.IGNORE_CASE,
)
