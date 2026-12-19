// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.BookmarkFolder
import org.lemma.browser.shell.history.BookmarkSort
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryPrivacy
import org.lemma.browser.shell.history.HistoryStore
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33MigrationFixture {
    private const val LEGACY_ADDRESS = "https://garden.example.invalid/legacy"

    @JvmStatic fun run(context: Context) {
        val name = "b33-library-v1-${UUID.randomUUID()}.db"
        try {
            createV1(context, name)
            val database = Room.databaseBuilder(context, HistoryDatabase::class.java, name)
                .addMigrations(HistoryDatabase.MIGRATION_1_2).build()
            try {
                assertEquals(2, database.openHelper.writableDatabase.version)
                database.openHelper.writableDatabase.query("SELECT identity_hash FROM room_master_table WHERE id = 42")
                    .use { rows ->
                        assertTrue(rows.moveToFirst())
                        assertEquals("fcf28514a105e2837cb93a66d0f5968f", rows.getString(0))
                    }
                assertLibraryData(database)
            } finally {
                database.close()
            }
            val reopened = Room.databaseBuilder(context, HistoryDatabase::class.java, name)
                .addMigrations(HistoryDatabase.MIGRATION_1_2).build()
            try {
                assertEquals(2, reopened.openHelper.writableDatabase.version)
                assertEquals(3, reopened.history().bookmarks("", 10).size)
                assertEquals("legacy-visit", reopened.history().historyInRange(100, 100).single().id)
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun createV1(context: Context, name: String) {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { database ->
            database.execSQL("CREATE TABLE history_visits (id TEXT NOT NULL, address TEXT NOT NULL, "
                + "title TEXT NOT NULL, visitedAt INTEGER NOT NULL, PRIMARY KEY(id))")
            database.execSQL("CREATE INDEX index_history_visits_address ON history_visits (address)")
            database.execSQL("CREATE INDEX index_history_visits_visitedAt ON history_visits (visitedAt)")
            database.execSQL("CREATE TABLE bookmarks (address TEXT NOT NULL, title TEXT NOT NULL, "
                + "savedAt INTEGER NOT NULL, PRIMARY KEY(address))")
            database.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            database.execSQL("INSERT INTO room_master_table VALUES (42, 'c82ae945007f1c49282c4aeda6143e19')")
            database.execSQL("INSERT INTO history_visits VALUES (?, ?, ?, ?)",
                arrayOf("legacy-visit", LEGACY_ADDRESS, "Orchid care", 100L))
            database.execSQL("INSERT INTO bookmarks VALUES (?, ?, ?)",
                arrayOf(LEGACY_ADDRESS, "Legacy bookmark", 200L))
            database.version = 1
        }
    }

    private fun assertLibraryData(database: HistoryDatabase) {
        val dao = database.history()
        val visit = dao.historyInRange(100, 100).single()
        assertEquals("legacy-visit", visit.id)
        assertEquals(LEGACY_ADDRESS, visit.address)
        assertEquals("Orchid care", visit.title)

        val legacy = dao.bookmarksInFolder(BookmarkFolder.MOBILE_ID).single()
        assertEquals(LEGACY_ADDRESS, legacy.address)
        assertEquals(LEGACY_ADDRESS, legacy.id)
        assertEquals("Legacy bookmark", legacy.title)
        assertEquals(200L, legacy.savedAt)
        assertNull(legacy.lastOpenedAt)

        val store = HistoryStore.fromDatabase(database)
        val folder = await<BookmarkFolder> { store.createBookmarkFolder("Orchids", BookmarkFolder.MOBILE_ID, it) }
        dao.markBookmarkOpened(legacy.id, 300)
        await { store.moveBookmarks(listOf(legacy.id), folder.id, it) }
        val alternate = "https://garden.example.invalid/new"
        await { store.editBookmark(legacy.id, "Updated bookmark", alternate, it) }
        assertTrue(dao.bookmarksInFolder(BookmarkFolder.MOBILE_ID).isEmpty())
        val moved = dao.bookmarksInFolder(folder.id).single()
        assertEquals(legacy.id, moved.id)
        assertEquals(alternate, moved.address)
        assertEquals(legacy.savedAt, moved.savedAt)
        assertEquals(300L, moved.lastOpenedAt ?: -1L)

        val removed = await<List<Bookmark>> { store.deleteBookmarks(listOf(legacy.id, legacy.id), it) }
        assertEquals(listOf(legacy.id), removed.map(Bookmark::id))
        assertTrue(dao.bookmarksInFolder(folder.id).isEmpty())
        await { store.restoreBookmarks(removed, it) }
        val restored = dao.bookmarksInFolder(folder.id).single()
        assertEquals("Updated bookmark", restored.title)
        assertEquals(alternate, restored.address)
        assertEquals(300L, restored.lastOpenedAt ?: -1L)

        val exported = ByteArrayOutputStream()
        await { store.exportBookmarks({ exported }, it) }
        val html = exported.toString(Charsets.UTF_8.name())
        assertTrue(html.contains(alternate))
        assertTrue(html.contains("Orchids"))
        val withHostileLinks = html + """<DL><p>
            <script><A HREF="https://hidden.example.invalid/">hidden</A></script>
            <A HREF="java&#x73;cript:void(0)">unsafe</A>
            </DL><p>"""
        assertEquals(1, await<Int> { store.importBookmarks({ withHostileLinks.byteInputStream() }, it) })
        assertEquals(2, dao.bookmarks("", 10).size)
        assertEquals(listOf(alternate), dao.suggestBookmarks("", 10).map(Bookmark::address))

        val deleted = await<List<HistoryEntry>> { store.deleteVisits(listOf(visit.id), it) }.single()
        assertTrue(dao.historyInRange(100, 100).isEmpty())
        await { store.restoreVisits(listOf(deleted), it) }
        assertEquals(visit.id, dao.historyInRange(100, 100).single().id)

        val newest = Bookmark("newest", "Aster", 500, folder.id, null, "https://garden.example.invalid/aster")
        dao.bookmark(newest)
        val byDate = await<List<Bookmark>> { store.bookmarks(folder.id, "", BookmarkSort.NEWEST, it) }
        val byOpened = await<List<Bookmark>> { store.bookmarks(folder.id, "", BookmarkSort.LAST_OPENED, it) }
        assertEquals(listOf(newest.id, legacy.id), byDate.map(Bookmark::id))
        assertEquals(listOf(legacy.id, newest.id), byOpened.map(Bookmark::id))
        assertPrivacyErasure(store, visit, newest)
    }

    private fun assertPrivacyErasure(store: HistoryStore, visit: HistoryEntry, bookmark: Bookmark) {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val allowed = java.util.concurrent.atomic.AtomicBoolean(false)
        HistoryPrivacy.install { calls.incrementAndGet(); allowed.get() }.use {
            fun visits() = await<List<HistoryEntry>> { store.historyInRange(100, 100, it) }
            assertEquals(visit.id, visits().single().id)
            val bookmarks = await<List<Bookmark>> { store.deleteBookmarks(listOf(bookmark.id), it) }
            await { store.restoreBookmarks(bookmarks, it) }
            assertTrue(await<List<HistoryEntry>> { store.deleteVisits(emptyList(), it) }.isEmpty())
            assertEquals(0, calls.get())
            val refused = runCatching { await<Int> { store.clearHistory(100, 100, it) } }
            assertTrue(refused.isFailure)
            assertEquals(visit.id, visits().single().id)
            assertEquals(1, calls.get())
            allowed.set(true)
            assertEquals(1, await<Int> { store.clearHistory(100, 100, it) })
            assertTrue(visits().isEmpty())
            await { store.restoreVisits(listOf(visit), it) }
            assertEquals(2, calls.get())
            val deleted = await<List<HistoryEntry>> { store.deleteVisits(listOf(visit.id, visit.id), it) }
            assertEquals(visit.id, deleted.single().id)
            await { store.restoreVisits(deleted, it) }
            assertEquals(visit.id, visits().single().id)
            assertEquals(3, calls.get())
        }
    }

    private fun <T> await(operation: ((Result<T>) -> Unit) -> Unit): T {
        val results = LinkedBlockingQueue<Result<T>>()
        operation { results.add(it) }
        return checkNotNull(results.poll(10, TimeUnit.SECONDS)) { "Library operation timed out" }.getOrThrow()
    }
}
