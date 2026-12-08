// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import java.net.URI
import java.util.Locale

internal data class MiniFaviconHead(val icons: List<URI>, val complete: Boolean)

/** Reads favicon declarations from an inert HTML head prefix. */
internal fun parseMiniFaviconHead(document: URI, source: String): MiniFaviconHead {
    var cursor = if (source.startsWith('\ufeff')) 1 else 0
    var complete = false
    var base: String? = null
    val links = mutableListOf<HeadTag>()

    while (cursor < source.length) {
        cursor = source.skipSpace(cursor)
        if (cursor == source.length) break
        if (source[cursor] != '<') {
            complete = true
            break
        }
        if (source.startsWith("<!--", cursor)) {
            val end = source.indexOf("-->", cursor + 4)
            if (end < 0) break
            cursor = end + 3
            continue
        }
        val tag = source.headTag(cursor) ?: break
        cursor = tag.next
        when {
            tag.name == "link" && links.size < 16 && tag.isIcon() -> links.add(tag)
            tag.name == "base" && base == null -> base = tag.attributes["href"]
            tag.name in rawHeadTags -> {
                val end = source.endOfRawTag(tag.name, cursor)
                if (end < 0) break
                cursor = end
            }
            tag.name == "template" -> {
                val end = source.endOfTemplate(cursor)
                if (end < 0) break
                cursor = end
            }
            tag.name in passiveHeadTags || tag.name.startsWith('!') || tag.name.startsWith('?') -> Unit
            else -> {
                complete = true
                break
            }
        }
    }

    val icons = links.mapNotNull { link ->
        val href = link.attributes["href"] ?: return@mapNotNull null
        MiniFaviconPolicy.declaredIcon(document, base, href, link.attributes["type"].orEmpty())
    }.distinct().take(3)
    return MiniFaviconHead(icons, complete)
}

private val rawHeadTags = setOf("script", "style", "title", "noscript", "noframes")
private val passiveHeadTags = setOf("html", "head", "meta", "base", "link", "basefont", "bgsound")
private val space = Regex("[\\t\\n\\u000c\\r ]+")
private val characterReference = Regex("&(#x[0-9a-f]{1,6}|#[0-9]{1,7}|amp|quot|apos|lt|gt);", RegexOption.IGNORE_CASE)

private data class HeadTag(val name: String, val attributes: Map<String, String>, val next: Int) {
    fun isIcon(): Boolean = attributes["rel"].orEmpty().split(space).any { it.equals("icon", ignoreCase = true) }
}

private fun String.headTag(start: Int): HeadTag? {
    var cursor = start + 1
    if (getOrNull(cursor) == '/') cursor++
    val nameEnd = indexFrom(cursor) { it.htmlSpace() || it == '/' || it == '>' }
    if (nameEnd == cursor || nameEnd >= length) return null
    val name = substring(start + 1, nameEnd).lowercase(Locale.ROOT)
    cursor = nameEnd
    val attributes = mutableMapOf<String, String>()
    while (cursor < length) {
        cursor = skipSpace(cursor)
        when (getOrNull(cursor)) {
            '>' -> return HeadTag(name, attributes, cursor + 1)
            '/' -> { cursor++; continue }
            '<', null -> return null
        }
        val attributeEnd = indexFrom(cursor) { it.htmlSpace() || it == '=' || it == '/' || it == '>' || it == '<' }
        if (attributeEnd == cursor) return null
        val attribute = substring(cursor, attributeEnd).lowercase(Locale.ROOT)
        cursor = skipSpace(attributeEnd)
        var value = ""
        if (getOrNull(cursor) == '=') {
            cursor = skipSpace(cursor + 1)
            val quote = getOrNull(cursor)
            val quoted = quote == '\'' || quote == '"'
            val valueStart = if (quoted) cursor + 1 else cursor
            val valueEnd = if (quoted) indexOf(checkNotNull(quote), valueStart)
                else indexFrom(valueStart) { it.htmlSpace() || it == '>' || it == '<' }
            if (valueEnd < 0 || valueEnd >= length) return null
            if (attribute == "rel" || attribute == "href" || attribute == "type") {
                value = substring(valueStart, valueEnd).decodeReferences()
            }
            cursor = if (quoted) valueEnd + 1 else valueEnd
        }
        attributes.putIfAbsent(attribute, value)
    }
    return null
}

private fun String.endOfRawTag(name: String, from: Int): Int {
    var cursor = from
    while (cursor < length) {
        val end = indexOf("</$name", cursor, ignoreCase = true)
        if (end < 0) break
        val tail = getOrNull(end + name.length + 2)
        if (tail == '>' || tail == '/' || tail?.htmlSpace() == true) return headTag(end)?.next ?: -1
        cursor = end + 2
    }
    return -1
}

private fun String.endOfTemplate(from: Int): Int {
    var depth = 1
    var cursor = from
    while (cursor < length) {
        val opening = indexOf('<', cursor)
        if (opening < 0) break
        if (startsWith("<!--", opening)) {
            val end = indexOf("-->", opening + 4)
            if (end < 0) break
            cursor = end + 3
            continue
        }
        val tag = headTag(opening)
        cursor = tag?.next ?: opening + 1
        when (tag?.name) {
            "template" -> depth++
            "/template" -> if (--depth == 0) return cursor
            in rawHeadTags -> {
                cursor = endOfRawTag(checkNotNull(tag).name, cursor)
                if (cursor < 0) break
            }
        }
    }
    return -1
}

private fun String.decodeReferences(): String = characterReference.replace(this) { match ->
    val value = match.groupValues[1].lowercase(Locale.ROOT)
    when (value) {
        "amp" -> "&"
        "quot" -> "\""
        "apos" -> "'"
        "lt" -> "<"
        "gt" -> ">"
        else -> {
            val number = if (value.startsWith("#x")) value.drop(2).toIntOrNull(16) else value.drop(1).toIntOrNull()
            if (number != null && number in 1..0x10ffff && number !in 0xd800..0xdfff) {
                String(Character.toChars(number))
            } else match.value
        }
    }
}

private fun String.skipSpace(from: Int): Int = indexFrom(from) { !it.htmlSpace() }

private inline fun String.indexFrom(from: Int, found: (Char) -> Boolean): Int {
    for (index in from until length) if (found(this[index])) return index
    return length
}

private fun Char.htmlSpace(): Boolean = this == ' ' || this == '\t' || this == '\r' || this == '\n' || this == '\u000c'
