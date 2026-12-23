// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.BookmarkSort
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.openBookmarks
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

    /** A synthetic owner-only Download exercises the actual Personal share and focused dialog. */
    @android.annotation.TargetApi(29)
    fun testSharedFileStaysAPreviewUntilBringAndUndoRemovesTheImport() {
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val store = HistoryStore.personal(context)
        val chrome = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val prior = keys.associateWith { key -> chrome.all[key] as? Boolean }
        val token = UUID.randomUUID().toString()
        val name = "bookmarks-${token.take(8)}.html"
        val folder = "From $token"
        val address = "https://fixture.invalid/$token"
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/html")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        var activity: LinePartsActivity? = null
        var shell: ManualTabView? = null
        fun snapshot(): Pair<Set<String>, Set<String>> {
            val folders = await<List<BookmarkFolder>>(store::bookmarkFolders)
            val stars = folders.flatMap { row ->
                await<List<Bookmark>> { store.bookmarks(row.id, "", BookmarkSort.NEWEST, it) }
            }
            return folders.map { it.id }.toSet() to stars.map { it.id }.toSet()
        }
        try {
            val html = """<DL><DT><H3>$folder</H3><DL><DT><A HREF="$address">Fixture</A></DL></DL>"""
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(html.toByteArray()) }
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
            val host = instrumentation.startActivitySync(Intent(context, LinePartsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LinePartsActivity
            activity = host
            val view = ui { ManualTabView.personal(host, "about:blank").also { shell = it; host.setContentView(it) } }
            waitFor("Personal focus") { view.isShown && view.hasWindowFocus() && view.canReceivePersonalTab() }
            val baseline = snapshot()
            assertTrue(ui { view.openBookmarks(uri) })
            val bring = context.getString(R.string.line_setup_bring)
            val undo = context.getString(R.string.library_undo)
            val detail = name + "\n" + context.resources.getQuantityString(R.plurals.line_setup_file_stars, 1, 1)
            waitFor("focused file preview and Bring") {
                !view.hasWindowFocus() && label(detail) != null && button(bring) != null
            }
            assertEquals(baseline, snapshot())
            assertFalse(await<Boolean> { store.isBookmarked(address, it) })
            assertTrue(ui { checkNotNull(button(bring)).performClick() })
            waitFor("one Undo after Bring") { button(undo) != null && label(bring) == null }
            val imported = snapshot()
            assertEquals(1, (imported.first - baseline.first).size)
            assertEquals(1, (imported.second - baseline.second).size)
            assertTrue(await<Boolean> { store.isBookmarked(address, it) })
            assertTrue(ui { checkNotNull(button(undo)).performClick() })
            val removed = context.resources.getQuantityString(R.plurals.line_setup_removed, 1, 1)
            waitFor("Undo receipt") { label(removed) != null && label(undo) == null && label(bring) == null }
            assertEquals(baseline, snapshot())
            assertFalse(await<Boolean> { store.isBookmarked(address, it) })
        } finally {
            try { ui { shell?.close(); activity?.finish() } } finally {
                chrome.edit().apply {
                    for ((key, value) in prior) if (value == null) remove(key) else putBoolean(key, value)
                }.apply()
                resolver.delete(uri, null, null)
            }
        }
    }

    private fun <T> ui(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun waitFor(what: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (!ui(ready)) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $what" }
            SystemClock.sleep(32)
        }
    }

    @android.annotation.TargetApi(29)
    private fun label(words: String): TextView? {
        fun find(view: View): TextView? {
            if (!view.isShown) return null
            if (view is TextView && view.text.toString() == words && view.getGlobalVisibleRect(Rect())) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }.firstNotNullOfOrNull(::find)
    }

    @android.annotation.TargetApi(29)
    private fun button(words: String): View? = generateSequence<View>(label(words)) { it.parent as? View }
        .firstOrNull { it.isClickable && it.isEnabled && it.hasWindowFocus() }
}
