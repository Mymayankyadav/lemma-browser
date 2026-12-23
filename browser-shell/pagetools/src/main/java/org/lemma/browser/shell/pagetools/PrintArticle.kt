// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.net.URI
import org.json.JSONObject

internal enum class PrintPaper(val width: Int, val height: Int) {
    A4(595, 842), A4_ACROSS(842, 595), LETTER(612, 792), LETTER_ACROSS(792, 612);
    fun next() = entries[(ordinal + 1) % entries.size]
}

internal data class PrintOptions(
    val paper: PrintPaper = PrintPaper.A4,
    val pictures: Boolean = true,
    val links: Boolean = false,
)

internal sealed interface PrintPart {
    data class Words(val text: String) : PrintPart
    data class Picture(val jpeg: String) : PrintPart
}

internal class PrintArticle private constructor(
    val title: String,
    private val content: List<PrintPart>,
    private val links: List<PrintPart.Words>,
) {
    fun body(options: PrintOptions): Sequence<PrintPart> = sequence {
        for (part in content) if (options.pictures || part !is PrintPart.Picture) yield(part)
        if (options.links) yieldAll(links)
    }

    companion object {
        /** Fail the whole extraction on a malformed article, never print an apparently complete prefix. */
        @JvmStatic fun read(source: JSONObject): PrintArticle? = runCatching {
            val title = (source.get("title") as String).also { require(it.length <= 300) }
            val raw = source.getJSONArray("items")
            require(raw.length() in 1..4120)
            var words = 0
            var pictures = 0
            var encoded = 0
            val content = List(raw.length()) { index ->
                val part = raw.getJSONObject(index)
                require(part.length() == 1)
                if (part.has("words")) {
                    val text = part.get("words") as String
                    words += text.length
                    require(text.isNotBlank() && words <= 120000)
                    PrintPart.Words(text)
                } else {
                    val jpeg = part.get("jpeg") as String
                    encoded += jpeg.length
                    require(++pictures <= 24 && jpeg.isNotBlank() && encoded <= 2000000)
                    PrintPart.Picture(jpeg)
                }
            }
            require(words > 0)
            val addresses = source.getJSONArray("links")
            require(addresses.length() in 0..200)
            val links = List(addresses.length()) { index ->
                val row = addresses.getJSONObject(index)
                val label = row.get("words") as String
                val address = row.get("address") as String
                require(label.isNotBlank() && label.length <= 500 && address.length <= 4096)
                val url = URI(address)
                require(url.scheme in setOf("http", "https") && !url.host.isNullOrBlank() && url.rawUserInfo == null)
                PrintPart.Words("${index + 1}. $label\n$address")
            }
            PrintArticle(title, content, links)
        }.getOrNull()
    }
}
