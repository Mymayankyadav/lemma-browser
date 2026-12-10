// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue

object Bf1HistoryFixtures {
    @JvmStatic fun runDaoTests(context: Context) {
        val db = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).build()
        try {
            val dao = db.history()
            val orchid = "https://garden.example.invalid/orchid"
            val lily = "https://garden.example.invalid/lily"
            dao.visit(HistoryEntry("first", orchid, "Growing Orchids", 100))
            dao.visit(HistoryEntry("second", orchid, "", 200))
            dao.visit(HistoryEntry("third", lily, "100% lilies", 200))
            dao.updateTitle("second", "Orchid care")
            dao.bookmark(Bookmark(orchid, "Orchid notes", 300))
            dao.bookmark(Bookmark(orchid, "Orchid guide", 400))

            assertEquals(listOf("second", "first"), dao.search("ORCHID", 20).map { it.id })
            assertEquals(listOf("third"), dao.search("%", 20).map { it.id })
            assertEquals(listOf("third", "second"), dao.suggest("garden", 20).map { it.id })
            assertEquals(listOf("first"), dao.suggest("growing", 20).map { it.id })
            assertEquals(listOf("third"), dao.suggest("garden", 1).map { it.id })
            assertEquals(listOf("third", "second"), dao.recent(200, 20).map { it.id })
            assertEquals("Orchid care", dao.search("care", 20).single().title)
            assertEquals("Orchid guide", dao.bookmarks("orchid", 20).single().title)
            assertTrue(dao.bookmarks("lily", 20).isEmpty())

            dao.clearHistory()
            assertTrue(dao.search("", 20).isEmpty())
            assertTrue(dao.suggest("", 20).isEmpty())
            assertEquals(orchid, dao.bookmarks("", 20).single().address)
            dao.removeBookmark(orchid)
            assertTrue(dao.bookmarks("", 20).isEmpty())

            // Exercise Room's actual default-method dispatch and Android ICU host canonicalization.
            val unicode = "bücher.example.invalid"
            val address = "https://xn--bcher-kva.example.invalid/reading"
            dao.visit(HistoryEntry("idn", address, "Reading room", 500))
            dao.bookmark(Bookmark(address, "Reading room", 500))
            dao.visit(HistoryEntry("unicode-title", "https://title.example.invalid/", unicode, 600))
            assertEquals(setOf("idn", "unicode-title"), dao.search(unicode, 20).map { it.id }.toSet())
            assertEquals(setOf("idn", "unicode-title"), dao.suggest(unicode, 20).map { it.id }.toSet())
            assertEquals(setOf("idn", "unicode-title"), dao.libraryHistoryPage(unicode, 20, 0).map { it.id }.toSet())
            assertEquals(address, dao.bookmarks(unicode, 20).single().address)
            assertEquals(address, dao.suggestBookmarks(unicode, 20).single().address)
            assertEquals(listOf("idn"), dao.search("https://$unicode/reading", 20).map { it.id })
        } finally {
            db.close()
        }
    }

    @JvmStatic fun awaitVisitCount(context: Context, since: Long, address: String, expected: Int) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var count: Int
        do {
            count = recent(context, since).count { it.address == address }
            if (count >= expected) break
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        assertEquals("Visits to $address", expected, count)
    }

    @JvmStatic fun assertPersonalOnly(context: Context, since: Long, personal: String, privatePage: String) {
        val history = recent(context, since)
        assertEquals("Each personal navigation should be recorded", 2, history.count { it.address == personal })
        assertFalse("Private navigation was recorded", history.any { it.address == privatePage })
    }

    private fun recent(context: Context, since: Long): List<HistoryEntry> {
        val rows = LinkedBlockingQueue<Result<List<HistoryEntry>>>()
        HistoryStore.personal(context).recent(since, 200) { rows.add(it) }
        return checkNotNull(rows.poll(10, TimeUnit.SECONDS)) { "History read timed out" }.getOrThrow()
    }
}
