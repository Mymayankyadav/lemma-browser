// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class SharedBookmarksTest {
    @Test fun previewKeepsTheFileNameCountAndNestedFoldersWithoutAWritableStore() {
        val input = """<!DOCTYPE NETSCAPE-Bookmark-file-1><DL>
            <DT><H3>Lessons</H3><DL><DT><A HREF="https://fixture.invalid/one">One</A>
            <DT><H3>Next</H3><DL><DT><A HREF="https://fixture.invalid/two">Two</A></DL>
            <DT><A HREF="https://fixture.invalid/one">Duplicate</A>
            <DT><A HREF="javascript:alert(1)">Ignored</A></DL></DL>""".trimIndent()
        val preview = SharedBookmarks.preview("lesson-stars.html", input.byteInputStream())
        assertEquals("lesson-stars.html", preview.name)
        assertEquals(3, preview.count)
        assertEquals(listOf("Lessons", "Next"), preview.folders.map { it.title })
        assertEquals(BookmarkFolder.MOBILE_ID, preview.folders.first().parent)
        assertEquals(preview.folders.first().id, preview.folders[1].parent)
        assertEquals(listOf("One", "Two", "Duplicate"), preview.links.map { it.title })
    }

    @Test fun exactlyTwentyThousandStarsFitButTheNextStarFailsBeforeAnyImport() {
        val html = buildString {
            append("<DL>")
            repeat(SharedBookmarks.MAX_STARS) { append("<DT><A HREF='https://fixture.invalid/a'>A</A>") }
            append("</DL>")
        }
        assertEquals(20_000, SharedBookmarks.preview("stars", html.byteInputStream()).count)
        val extra = html.removeSuffix("</DL>") + "<DT><A HREF='https://fixture.invalid/extra'>Extra</A></DL>"
        val error = assertThrows(SharedBookmarkLimit::class.java) { SharedBookmarks.preview("stars", extra.byteInputStream()) }
        assertEquals(SharedBookmarkLimit.Kind.STARS, error.kind)
    }

    @Test fun byteLimitCountsActualIgnoredContentAndClosesTheProvider() {
        val exact = Spaces(20_000_000L)
        assertEquals(0, SharedBookmarks.preview("spaces", exact).count)
        assertTrue(exact.closed)
        val larger = Spaces(20_000_001L)
        val error = assertThrows(SharedBookmarkLimit::class.java) { SharedBookmarks.preview("spaces", larger) }
        assertEquals(SharedBookmarkLimit.Kind.BYTES, error.kind)
        assertTrue(larger.closed)
        assertEquals(20_000_001L, larger.read)
    }

    @Test fun multibyteContentUsesBytesRatherThanCharacters() {
        val before = "<DL><DT><A HREF='https://fixture.invalid/one'>कक्षा</A></DL>".toByteArray(Charsets.UTF_8)
        val preview = SharedBookmarks.preview("saved.html", before.inputStream())
        assertEquals(1, preview.count)
        assertEquals("कक्षा", preview.links.single().title)
    }

    private class Spaces(private val size: Long) : InputStream() {
        var read = 0L
        var closed = false
        override fun read(): Int = if (read == size) -1 else { read++; ' '.code }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (read == size) return -1
            val count = minOf(length.toLong(), size - read).toInt()
            buffer.fill(' '.code.toByte(), offset, offset + count)
            read += count
            return count
        }
        override fun close() { closed = true }
    }
}
