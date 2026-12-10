// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.net.URI

/** Serializes an isolated page-map projection. Its text is always escaped as data. */
object CompanionOutline {
    const val MAX_BYTES = 16 * 1024
    private val tags = "h1 h2 h3 h4 h5 h6 p ul ol li table thead tbody tr th td a code pre figure figcaption img"
        .split(' ').toSet()
    private val drop = setOf("script", "style", "template", "noscript", "input", "select", "textarea", "button", "option")
    private val token = Regex("""<(/?)([a-z][a-z0-9]*)(?:\s+([a-z]+)\s*=\s*(?:"([^"<>]*)"|'([^'<>]*)'|([^\s"'`=<>]+)))?\s*(/?)>""")

    sealed interface Node {
        data class Text(val value: String) : Node
        data class Element(
            val tag: String,
            val children: List<Node> = emptyList(),
            val href: String? = null,
            val alt: String? = null,
            val hidden: Boolean = false,
            val editable: Boolean = false,
        ) : Node
    }

    fun render(nodes: List<Node>): String {
        val output = StringBuilder()
        var bytes = 0
        fun append(value: String, reserved: Int): Boolean {
            val size = value.toByteArray(Charsets.UTF_8).size
            if (bytes + size + reserved > MAX_BYTES) return false
            bytes += size
            output.append(value)
            return true
        }

        fun renderNode(node: Node, depth: Int, reserved: Int): Boolean {
            if (depth > 48) return true
            if (node is Node.Text) {
                val text = escape(node.value)
                if (append(text, reserved)) return true
                for (point in node.value.codePoints().toArray()) {
                    if (!append(escape(String(Character.toChars(point))), reserved)) return false
                }
                return true
            }
            node as Node.Element
            if (node.hidden || node.editable || node.tag in drop) return true
            if (node.tag !in tags) return node.children.all { renderNode(it, depth + 1, reserved) }
            val attribute = when (node.tag) {
                "a" -> node.href?.takeIf(::safeLink)?.let { " href=\"${escape(it)}\"" }
                "img" -> node.alt?.let { " alt=\"${escape(it)}\"" }
                else -> null
            }.orEmpty()
            val closing = if (node.tag == "img") "" else "</${node.tag}>"
            if (!append("<${node.tag}$attribute>", reserved + closing.length)) return false
            val complete = node.tag == "img" || node.children.all { renderNode(it, depth + 1, reserved + closing.length) }
            append(closing, reserved)
            return complete
        }

        nodes.all { renderNode(it, 0, 0) }
        return output.toString()
    }

    fun isClean(outline: String): Boolean {
        if (outline.toByteArray(Charsets.UTF_8).size > MAX_BYTES || '\u0000' in outline) return false
        val open = ArrayDeque<String>()
        var offset = 0
        while (true) {
            val start = outline.indexOf('<', offset)
            if (start < 0) return open.isEmpty()
            val match = token.matchAt(outline, start) ?: return false
            val (closing, tag, attribute, quoted, singleQuoted, bare, selfClosing) = match.destructured
            if (tag !in tags) return false
            if (closing.isNotEmpty()) {
                if (attribute.isNotEmpty() || selfClosing.isNotEmpty() || open.removeLastOrNull() != tag) return false
            } else {
                if (attribute.isNotEmpty() && !(tag == "img" && attribute == "alt") &&
                    !(tag == "a" && attribute == "href" &&
                        safeLink(quoted.ifEmpty { singleQuoted.ifEmpty { bare } }))
                ) return false
                if (tag != "img") {
                    if (selfClosing.isNotEmpty()) return false
                    open.addLast(tag)
                }
            }
            offset = match.range.last + 1
        }
    }

    private fun safeLink(value: String): Boolean {
        if (value.isBlank() || value.length > 240 || value.startsWith("//") ||
            value.any { it.isWhitespace() || it.isISOControl() || it == '\\' }
        ) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return if (uri.isAbsolute) {
            uri.scheme in setOf("http", "https") && uri.host != null && uri.rawUserInfo == null
        } else !uri.isOpaque && uri.rawAuthority == null && '&' !in value.takeWhile { it !in "/?#" }
    }

    private fun escape(text: String): String = buildString {
        text.forEach { character ->
            when (character) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\u0000' -> Unit
                else -> append(character)
            }
        }
    }
}
