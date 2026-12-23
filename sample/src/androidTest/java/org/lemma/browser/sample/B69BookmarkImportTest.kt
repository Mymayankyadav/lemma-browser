// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.test.InstrumentationTestCase
import androidx.room.Room
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.BookmarkFolder
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.SharedBookmarkFile
import org.lemma.browser.shell.history.SharedBookmarkUndo
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The real Room store proves preview, atomic confirmation, duplicate imports and exact Undo. */
class B69BookmarkImportTest : InstrumentationTestCase() {
    fun testSharingWaitsForBringAndOneUndoKeepsEditedStarsAndExistingFolders() {
        val context = instrumentation.targetContext
        val name = "b69-import-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, name).build()
        try {
            val dao = db.history()
            dao.createBookmarkFolder(BookmarkFolder("existing", "Existing", BookmarkFolder.MOBILE_ID))
            dao.bookmark(Bookmark("old", "Owner's older star", 1, "existing", null, "https://fixture.invalid/old"))
            val store = HistoryStore.fromDatabase(db)
            val html = """<DL><DT><H3>From file</H3><DL>
                <DT><A HREF="https://fixture.invalid/one">One</A>
                <DT><A HREF="https://fixture.invalid/two">Two</A>
                <DT><A HREF="https://fixture.invalid/one">Duplicate</A>
                <DT><A HREF="https://fixture.invalid/old">Changed old title</A>
                </DL></DL>""".trimIndent()
            val preview = await<SharedBookmarkFile> { done -> store.previewSharedBookmarks("fixture-stars.html", { html.byteInputStream() }, done) }
            assertEquals("fixture-stars.html", preview.name)
            assertEquals(4, preview.count)
            assertEquals(1, dao.countStars())
            assertEquals(listOf("existing"), dao.bookmarkFolders().map { it.id })
            val imported = await<SharedBookmarkUndo> { store.importSharedBookmarks(preview, it) }
            assertEquals(2, imported.count)
            assertEquals(3, dao.countStars())
            assertEquals(0, await<SharedBookmarkUndo> { store.importSharedBookmarks(preview, it) }.count)
            assertEquals(3, dao.countStars())
            val changed = dao.bookmarkByAddress("https://fixture.invalid/one")!!
            dao.editBookmark(changed.id, "Owner edited this", "https://fixture.invalid/edited")
            assertEquals(1, await<Int> { store.undoSharedBookmarks(imported, it) })
            assertEquals(2, dao.countStars())
            assertEquals("Owner edited this", dao.bookmarkByAddress("https://fixture.invalid/edited")!!.title)
            assertEquals("Owner's older star", dao.bookmarkByAddress("https://fixture.invalid/old")!!.title)
            assertEquals(2, dao.bookmarkFolders().size)
            assertEquals(0, await<Int> { store.undoSharedBookmarks(imported, it) })
        } finally { db.close(); context.deleteDatabase(name) }
    }

    fun testUndoRemovesOnlyNewEmptyFoldersFromTheSameImport() {
        val context = instrumentation.targetContext
        val name = "b69-import-folders-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, name).build()
        try {
            val dao = db.history()
            dao.createBookmarkFolder(BookmarkFolder("existing", "Existing", BookmarkFolder.MOBILE_ID))
            val store = HistoryStore.fromDatabase(db)
            val html = "<DL><DT><H3>New outer</H3><DL><DT><H3>New inner</H3><DL><DT><A HREF='https://fixture.invalid/one'>One</A></DL></DL></DL>"
            val preview = await<SharedBookmarkFile> { store.previewSharedBookmarks("folders.html", { html.byteInputStream() }, it) }
            assertEquals(1, dao.bookmarkFolders().size)
            val imported = await<SharedBookmarkUndo> { store.importSharedBookmarks(preview, it) }
            assertEquals(3, dao.bookmarkFolders().size)
            assertEquals(1, await<Int> { store.undoSharedBookmarks(imported, it) })
            assertEquals(listOf("existing"), dao.bookmarkFolders().map { it.id })
            assertEquals(0, dao.countStars())
        } finally { db.close(); context.deleteDatabase(name) }
    }

    private fun <T> await(start: ((Result<T>) -> Unit) -> Unit): T {
        val results = LinkedBlockingQueue<Result<T>>()
        start { results.add(it) }
        return checkNotNull(results.poll(10, TimeUnit.SECONDS)) { "Bookmark import callback missing" }.getOrThrow()
    }
}
