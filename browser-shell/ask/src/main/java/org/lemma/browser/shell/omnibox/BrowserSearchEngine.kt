// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.lemma.browser.shell.webAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Stable values for the Settings search-engine picker. */
enum class BrowserSearchEngine(
    val value: String,
    private val searchTemplate: String?,
    private val suggestionTemplate: String? = null,
) {
    GOOGLE("google", "https://www.google.com/search?q=%s", "https://suggestqueries.google.com/complete/search?client=firefox&q=%s"),
    DUCKDUCKGO("duckduckgo", "https://duckduckgo.com/?q=%s", "https://duckduckgo.com/ac/?type=list&q=%s"),
    BING("bing", "https://www.bing.com/search?q=%s", "https://www.bing.com/osjson.aspx?query=%s"),
    BRAVE("brave", "https://search.brave.com/search?q=%s", "https://search.brave.com/api/suggest?q=%s"),
    ECOSIA("ecosia", "https://www.ecosia.org/search?q=%s", "https://ac.ecosia.org/autocomplete?q=%s&type=list"),
    STARTPAGE("startpage", "https://www.startpage.com/sp/search?query=%s", "https://www.startpage.com/osuggestions?q=%s"),
    CUSTOM("custom", null);

    internal fun searchAddress(query: String, customTemplate: String?): String? =
        (searchTemplate ?: customTemplate?.takeIf(::isValidCustomSearchUrl))?.replace("%s", encode(query))

    internal fun suggestionAddress(query: String): String? = suggestionTemplate?.replace("%s", encode(query))

    internal fun searchTerms(address: String, customTemplate: String?): String? {
        val template = searchTemplate ?: customTemplate ?: return null
        val expected = parseTemplate(template) ?: return null
        val actual = webAddress(address) ?: return null
        if (!expected.scheme.equals(actual.scheme, true) || !expected.host.equals(actual.host, true) ||
            expected.port != actual.port
        ) return null

        val path = expected.rawPath.orEmpty()
        if (PLACEHOLDER in path) {
            return extractTerm(path, actual.rawPath.orEmpty())
        }
        if (path != actual.rawPath.orEmpty()) return null

        val expectedQuery = parameters(expected)
        val (key, pattern) = expectedQuery.entries.firstOrNull { PLACEHOLDER in it.value } ?: return null
        val actualQuery = parameters(actual)
        if (expectedQuery.any { (name, value) -> name != key && actualQuery[name] != value }) return null
        return actualQuery[key]?.let { extractTerm(pattern, it) }
    }

    companion object {
        internal fun fromValue(value: String?): BrowserSearchEngine = entries.firstOrNull { it.value == value } ?: GOOGLE

        /** The one query placeholder must be in the path or a query parameter value. */
        fun isValidCustomSearchUrl(template: String): Boolean = parseTemplate(template) != null
    }
}

private const val PLACEHOLDER = "LemmaBrowserEncodedSearchPlaceholder"

private fun parseTemplate(template: String): URI? {
    if (PLACEHOLDER in template || template.indexOf("%s") == -1 ||
        template.indexOf("%s") != template.lastIndexOf("%s")
    ) return null
    val uri = webAddress(template.replace("%s", PLACEHOLDER)) ?: return null
    return uri.takeIf { PLACEHOLDER in it.rawPath.orEmpty() || parameters(it).values.any { value -> PLACEHOLDER in value } }
}

private fun parameters(uri: URI): Map<String, String> = buildMap {
    uri.rawQuery?.split('&')?.forEach { parameter ->
        val key = parameter.substringBefore('=')
        if (key !in this && '=' in parameter) put(key, parameter.substringAfter('='))
    }
}

private fun extractTerm(pattern: String, value: String): String? {
    val prefix = pattern.substringBefore(PLACEHOLDER)
    val suffix = pattern.substringAfter(PLACEHOLDER)
    if (!value.startsWith(prefix) || !value.endsWith(suffix) || value.length < prefix.length + suffix.length) return null
    return try {
        URLDecoder.decode(value.substring(prefix.length, value.length - suffix.length), StandardCharsets.UTF_8.name())
            .takeIf { it.isNotBlank() }
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun encode(text: String): String = URLEncoder.encode(text, StandardCharsets.UTF_8.name()).replace("+", "%20")
