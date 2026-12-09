// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.lemma.browser.guard.networkOrigin

enum class FieldKind { TEXT, LINK }

private const val MAX_ROWS = 20
private const val MAX_FIELDS = 8
private const val MAX_FIELD_NAME_CHARS = 32
private const val MAX_LINK_CHARS = 2_048
private const val MAX_TEXT_CHARS = 240
// Canonicalizing a fixed query can replace each apostrophe with three characters.
private const val MAX_CANONICAL_URL_CHARS = MAX_LINK_CHARS * 3
// A canonical link is ASCII. JSON can double its characters, while a text field
// can expand to a six-character Unicode escape per code unit.
internal val MAX_RECIPE_RESULT_CHARS = MAX_ROWS * (
    MAX_FIELDS * (MAX_FIELD_NAME_CHARS + maxOf(MAX_LINK_CHARS * 2, MAX_TEXT_CHARS * 6) + 8) + 4
) + 512

internal fun isRecipeDocumentUrl(uri: String): Boolean =
    networkOrigin(uri, setOf("https"), MAX_CANONICAL_URL_CHARS) != null

data class RecipeArgument(val maxLength: Int, val pattern: Regex) {
    init {
        require(maxLength in 1..240)
    }

    internal fun verify(value: String) {
        require(value.length in 1..maxLength && value.none(Char::isISOControl) && pattern.matches(value)) {
            "Recipe argument did not match its declared bounds"
        }
    }
}

data class ExtractField(val name: String, val selector: String, val kind: FieldKind, val maxLength: Int = 160) {
    init {
        require(NAME.matches(name) && name !in setOf("constructor", "prototype", "__proto__"))
        require(safeSelector(selector) && maxLength in 1..MAX_TEXT_CHARS)
    }
}

class RecipeExtraction(
    val readySelector: String? = null,
    val waitMs: Int = 6_000,
    val rowSelector: String? = null,
    fields: List<ExtractField> = emptyList(),
    val maxRows: Int = MAX_ROWS,
    val publicReadability: Boolean = false,
) {
    val fields = fields.toList()

    init {
        require(readySelector == null || safeSelector(readySelector))
        require(waitMs in 1..12_000 && maxRows in 1..MAX_ROWS)
        require(if (publicReadability) rowSelector == null && fields.isEmpty()
            else rowSelector != null && safeSelector(rowSelector) && fields.size in 1..MAX_FIELDS)
        require(fields.map { it.name }.toSet().size == fields.size)
    }
}

data class RecipeRate(val perSession: Int = 10, val perDay: Int = 60, val minIntervalMs: Long = 3_000) {
    init {
        require(perSession in 1..100 && perDay in perSession..1000 && minIntervalMs in 250..60_000)
    }
}

/** Shipped recipe configuration. Tool callers supply values and returned link tokens. */
class SiteRecipe(
    val id: String,
    val profileId: String,
    val origin: String,
    val urlTemplate: String,
    arguments: Map<String, RecipeArgument> = emptyMap(),
    val extraction: RecipeExtraction,
    followPaths: Set<String> = emptySet(),
    val rate: RecipeRate = RecipeRate(),
) {
    private val arguments = arguments.toMap()
    private val followPaths = followPaths.toSet()

    init {
        require(RECIPE_ID.matches(id) && PROFILE.matches(profileId))
        require(origin == webOrigin(URI.create(origin)))
        require(followPaths.size <= 32 && followPaths.all(FOLLOW_PATH::matches))
        require(!extraction.publicReadability || followPaths.isEmpty())
        val placeholders = PLACEHOLDER.findAll(urlTemplate).map { it.groupValues[1] }.toSet()
        require(placeholders == arguments.keys && placeholders.size <= 12)
        val fixedUrl = urlTemplate.substringBefore('?')
        val query = urlTemplate.substringAfter('?', "")
        require(!PLACEHOLDER.containsMatchIn(fixedUrl) && query.split('&').none { parameter ->
            PLACEHOLDER.containsMatchIn(parameter.substringBefore('='))
        }) { "Recipe arguments may appear only in query values on a declared read path" }
        require(urlTemplate.startsWith("$origin/") && checked(PLACEHOLDER.replace(urlTemplate, "example")) != null)
    }

    internal fun resolve(values: Map<String, String>): String {
        require(values.keys == arguments.keys) { "Expected exactly the recipe's declared arguments" }
        for ((name, rule) in arguments) rule.verify(values.getValue(name))
        val url = PLACEHOLDER.replace(urlTemplate) { match ->
            val value = values.getValue(match.groupValues[1])
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
        }
        return requireNotNull(checked(url)) { "Recipe URL is outside the declared origin or malformed" }.toASCIIString()
    }

    internal fun follow(raw: String): String? {
        val uri = checked(raw) ?: return null
        if (uri.rawQuery != null || uri.rawPath != uri.path) return null
        return uri.toASCIIString().takeIf { uri.rawPath in followPaths }
    }

    private fun checked(raw: String): URI? {
        if (raw.length !in 1..MAX_LINK_CHARS || raw.any { it !in '!'..'~' || it == '\\' }) return null
        val query = raw.indexOf('?')
        val canonical = if (query == -1) raw else raw.take(query + 1) + raw.substring(query + 1).replace("'", "%27")
        val uri = try {
            URI.create(canonical)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (webOrigin(uri) != origin || uri.rawFragment != null || uri.normalize() != uri ||
            uri.path.isNullOrEmpty() || uri.path.split('/').any { it == "." || it == ".." } ||
            uri.rawPath.contains(ENCODED_PATH_SEPARATOR) ||
            uri.path.contains('\\') || uri.path.any(Char::isISOControl)
        ) return null
        return uri
    }

    private fun webOrigin(uri: URI): String? {
        val host = uri.host ?: return null
        if (uri.scheme != "https" || !HOST.matches(host) || uri.rawUserInfo != null ||
            uri.port !in -1..65_535 || uri.port == 0 || uri.port == 443 ||
            host.endsWith(".localhost") || host.endsWith(".local")
        ) return null
        return "https://$host" + if (uri.port == -1) "" else ":${uri.port}"
    }

    private companion object {
        val RECIPE_ID = Regex("[a-z0-9][a-z0-9_.-]{0,63}")
        val PROFILE = Regex("ai:[a-z0-9][a-z0-9_-]{0,63}")
        val PLACEHOLDER = Regex("\\{([a-z][a-z0-9_]{0,31})\\}")
        val FOLLOW_PATH = Regex("/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]*")
        val ENCODED_PATH_SEPARATOR = Regex("%(?:2f|5c|25)", RegexOption.IGNORE_CASE)
        val HOST = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,62}")
    }
}

private val NAME = Regex("[a-z][a-z0-9_]{0,${MAX_FIELD_NAME_CHARS - 1}}")
private fun safeSelector(value: String): Boolean = value.length in 1..160 && value.none(Char::isISOControl)
