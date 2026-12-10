// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.webAddress

enum class SuggestionScope { ALL, CLIPBOARD, TABS, BOOKMARKS, HISTORY, LEMMA, MONEY, WEB, ANSWERS, ASK, COMMANDS }

/** Providers use a stable id and scope. They suspend while doing disk or network work. */
interface SuggestionProvider {
    val id: String
    val scope: SuggestionScope
    suspend fun suggest(query: String, limit: Int): List<Suggestion>
}

/** A provider supplies a stable id per item and a match score between 0 and 1. */
data class Suggestion(
    val id: String,
    val title: String,
    val action: SuggestionAction,
    val subtitle: String? = null,
    val score: Double = 0.0,
    val updatedAtMillis: Long? = null,
)

sealed interface SuggestionAction {
    data class Navigate(val address: String) : SuggestionAction
    data class SwitchTab(val tabId: String, val address: String?) : SuggestionAction
    data class Search(val query: String) : SuggestionAction
    data class Ask(val question: String) : SuggestionAction
    data object SearchImage : SuggestionAction

    /** A host action runs only when the owner explicitly selects the row. */
    data class Host(val open: () -> Unit) : SuggestionAction
}

data class OmniboxTab(val id: String, val address: String?, val title: String = "", val privateMode: Boolean = false)

data class OmniboxHostHooks(
    val onVoiceSearch: (() -> Unit)? = null,
    val onSearchImage: (() -> Unit)? = null,
    val onAsk: ((String) -> Unit)? = null,
    val onCommand: ((String) -> Unit)? = null,
)

internal data class OmniboxQuery(val text: String, val scope: SuggestionScope, val scopedByPrefix: Boolean)

private val scopePrefix = Regex("^@(tabs|bookmarks|history|lemma|money|ask)(?:[\\s\\p{Z}]+|$)", RegexOption.IGNORE_CASE)

internal fun omniboxQuery(input: String, chip: SuggestionScope = SuggestionScope.ALL): OmniboxQuery {
    val text = input.trimStart()
    val prefix = scopePrefix.find(text)
    if (prefix != null) {
        val scope = SuggestionScope.valueOf(prefix.groupValues[1].uppercase())
        return OmniboxQuery(text.removeRange(prefix.range).trim(), scope, scopedByPrefix = true)
    }
    if (text.startsWith('/')) return OmniboxQuery(text.trimEnd(), SuggestionScope.COMMANDS, scopedByPrefix = true)
    return OmniboxQuery(text.trimEnd(), chip, scopedByPrefix = false)
}

internal data class InlineCompletion(val text: String, val suffixStart: Int, val address: String)

internal fun completeInline(input: String, query: OmniboxQuery, groups: List<SuggestionSection>, currentTabId: String? = null): InlineCompletion? {
    if (query.scope != SuggestionScope.ALL || query.text != input || input.isEmpty() || input.any(Char::isWhitespace)) return null
    val typedAddress = (addressBarInput(input, navigateSingleLabel = true) as? AddressBarInput.Web)?.address
    if (typedAddress != null && matchingOtherTab(typedAddress, groups, currentTabId) != null) return null
    return groups.asSequence()
        .filter { it.group == SuggestionGroup.TABS || it.group == SuggestionGroup.LIBRARY }
        .flatMap { it.rows.asSequence() }
        .mapNotNull { suggestion ->
            when (val action = suggestion.action) {
                is SuggestionAction.Navigate -> action.address
                is SuggestionAction.SwitchTab -> action.address
                else -> null
            }
        }
        .mapNotNull { address -> inlineAddress(input, address) }
        .firstOrNull()
}

private fun inlineAddress(input: String, address: String): InlineCompletion? {
    val uri = webAddress(address) ?: return null
    val origin = "${uri.scheme}://${uri.rawAuthority}"
    val includesScheme = "://" in input
    val remainder = input.substringAfter("://")
    val hasPath = remainder.any { it in "/?#" }
    val target = if (hasPath) address else origin
    val displayed = if (includesScheme) target else target.substringAfter("://")
    val prefixEnd = origin.length - if (includesScheme) 0 else uri.scheme.length + 3
    val hostChars = minOf(input.length, prefixEnd)
    if (displayed.length <= input.length || !displayed.regionMatches(0, input, 0, hostChars, ignoreCase = true) ||
        !displayed.regionMatches(hostChars, input, hostChars, input.length - hostChars)
    ) return null
    return InlineCompletion(input + displayed.substring(input.length), input.length, target)
}

internal fun removeInlineRemainder(completion: InlineCompletion?, text: String, start: Int, end: Int): String? =
    completion?.takeIf { it.text == text && it.suffixStart == start && it.text.length == end }?.text?.take(start)

internal sealed interface OmniboxSubmission {
    data object Ignore : OmniboxSubmission
    data object Invalid : OmniboxSubmission
    data class Open(val action: SuggestionAction) : OmniboxSubmission
}

internal fun submitOmnibox(
    query: OmniboxQuery,
    completion: InlineCompletion? = null,
    groups: List<SuggestionSection> = emptyList(),
    allowPrefixedAsk: Boolean = false,
    currentTabId: String? = null,
): OmniboxSubmission {
    // The legacy Ask submission deliberately rejects URL-leading phrases. The omnibox searches
    // phrases, while retaining the same credential/scheme checks and single-host navigation.
    val input = addressBarInput(query.text, navigateSingleLabel = query.text.none(Char::isWhitespace))
    if (input == AddressBarInput.Invalid) return OmniboxSubmission.Invalid
    if (query.scope == SuggestionScope.ASK) {
        val question = if (allowPrefixedAsk && query.scopedByPrefix) addressBarInput(query.text) as? AddressBarInput.Ask else null
        return question?.let { OmniboxSubmission.Open(SuggestionAction.Ask(it.question)) } ?: OmniboxSubmission.Ignore
    }
    if (query.scope == SuggestionScope.COMMANDS) return OmniboxSubmission.Ignore
    if (completion != null) return OmniboxSubmission.Open(SuggestionAction.Navigate(completion.address))
    // Reuse an exact open-tab match. Other suggestions must not divert an explicitly typed URL.
    if (query.scope == SuggestionScope.ALL && input is AddressBarInput.Web) {
        val existingTab = matchingOtherTab(input.address, groups, currentTabId)
        return OmniboxSubmission.Open(existingTab ?: SuggestionAction.Navigate(input.address))
    }
    if (input != AddressBarInput.Empty || query.scope != SuggestionScope.ALL) {
        groups.asSequence().flatMap { it.rows.asSequence() }.map(Suggestion::action).firstOrNull {
            it is SuggestionAction.Navigate || it is SuggestionAction.SwitchTab || (it is SuggestionAction.Search && input !is AddressBarInput.Web)
        }?.let { return OmniboxSubmission.Open(it) }
    }
    if (query.scope != SuggestionScope.ALL) return OmniboxSubmission.Ignore
    return when (input) {
        is AddressBarInput.Web -> OmniboxSubmission.Open(SuggestionAction.Navigate(input.address))
        is AddressBarInput.Ask -> OmniboxSubmission.Open(SuggestionAction.Search(input.question))
        AddressBarInput.Empty -> OmniboxSubmission.Ignore
        AddressBarInput.Invalid -> OmniboxSubmission.Invalid
    }
}

private fun matchingOtherTab(address: String, groups: List<SuggestionSection>, currentTabId: String?): SuggestionAction.SwitchTab? {
    val target = tabMatchAddress(address) ?: return null
    return groups.asSequence().filter { it.group == SuggestionGroup.TABS }
        .flatMap { it.rows.asSequence() }.map(Suggestion::action)
        .filterIsInstance<SuggestionAction.SwitchTab>()
        .firstOrNull { it.tabId != currentTabId && it.address?.let(::tabMatchAddress) == target }
}

internal fun tabMatchAddress(address: String) = webAddress(address)?.let { uri ->
    val defaultPort = if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
    val authority = if (uri.port == defaultPort) uri.rawAuthority.substringBeforeLast(':') else uri.rawAuthority
    // HTTP(S) sends an empty path as /. Preserve raw path, query and fragment distinctions.
    webAddress("${uri.scheme}://$authority${uri.rawPath.ifEmpty { "/" }}" +
        (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: ""))
}

private val pinOrOtp = Regex("\\p{Nd}(?:[\\s\\p{Z}.\\-]*\\p{Nd}){3,}")
// Suppress labelled secrets even when the code is alphabetic or mixed, not just digits.
// The owner can still explicitly submit the full search; this guards background suggestions.
private val secretLabel = Regex(
    "\\b(?:otp|pin|passcode|password|verification[\\s-]+code|one[\\s-]+time[\\s-]+(?:code|password)|" +
        "(?:security|login|sign[\\s-]*in|auth(?:entication)?|backup|recovery)[\\s-]+code)\\b",
    RegexOption.IGNORE_CASE,
)

internal fun maySendWebSuggestion(query: String): Boolean =
    query.length in 2..200 && '@' !in query && '/' !in query && ':' !in query &&
        !pinOrOtp.containsMatchIn(query) && !secretLabel.containsMatchIn(query) && addressBarInput(query) is AddressBarInput.Ask
