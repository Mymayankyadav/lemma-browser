// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import java.io.IOException
import java.io.InputStream

/** A parsed, immutable local preview. Confirmation never reopens a provider's changing file. */
class SharedBookmarkFile internal constructor(
    val name: String,
    internal val folders: List<SharedBookmarkFolder>,
    internal val links: List<SharedBookmarkLink>,
) {
    val count: Int get() = links.size
}

internal data class SharedBookmarkFolder(val id: String, val parent: String, val title: String)
internal data class SharedBookmarkLink(val folder: String, val address: String, val title: String,
    val savedAt: Long?, val openedAt: Long?)

class SharedBookmarkUndo internal constructor(
    internal val owner: Any,
    internal val stars: List<Bookmark>,
    internal val folders: List<BookmarkFolder>,
) {
    val count: Int get() = stars.size
    internal var used = false
}

class SharedBookmarkLimit(val kind: Kind) : IOException() {
    enum class Kind { BYTES, STARS }
}

internal object SharedBookmarks {
    const val MAX_BYTES = 20_000_000L
    const val MAX_STARS = 20_000

    fun preview(name: String, input: InputStream): SharedBookmarkFile {
        val folders = mutableListOf<SharedBookmarkFolder>()
        val links = mutableListOf<SharedBookmarkLink>()
        LimitedInput(input).bufferedReader(Charsets.UTF_8).use { reader ->
            NetscapeBookmarks.read(reader, ::historyAddress, object : NetscapeBookmarks.Receiver {
                override fun folder(parentId: String, title: String): String {
                    val label = title.trim().take(512)
                    if (label.isEmpty()) return parentId
                    val id = "import-folder-${folders.size}"
                    folders.add(SharedBookmarkFolder(id, parentId, label))
                    return id
                }

                override fun link(folderId: String, address: String, title: String, savedAt: Long?, openedAt: Long?) {
                    if (links.size == MAX_STARS) throw SharedBookmarkLimit(SharedBookmarkLimit.Kind.STARS)
                    links.add(SharedBookmarkLink(folderId, address, title.take(512), savedAt, openedAt))
                }
            })
        }
        val label = name.filterNot { it.isISOControl() }.trim().take(255).ifEmpty { "bookmarks" }
        return SharedBookmarkFile(label, folders.toList(), links.toList())
    }

    /** Counts actual provider bytes, including ignored HTML, rather than trusting its metadata. */
    private class LimitedInput(private val source: InputStream) : InputStream() {
        private var count = 0L
        override fun read(): Int = source.read().also { if (it != -1) accepted(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val allowed = minOf(length.toLong(), MAX_BYTES - count + 1L).toInt()
            return source.read(buffer, offset, allowed).also { if (it > 0) accepted(it) }
        }
        private fun accepted(amount: Int) {
            count += amount
            if (count > MAX_BYTES) throw SharedBookmarkLimit(SharedBookmarkLimit.Kind.BYTES)
        }
        override fun close() = source.close()
    }
}
