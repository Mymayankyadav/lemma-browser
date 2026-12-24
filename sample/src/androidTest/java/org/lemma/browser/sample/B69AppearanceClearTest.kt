// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.test.InstrumentationTestCase
import androidx.room.Room
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HiddenPart
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class B69AppearanceClearTest : InstrumentationTestCase() {
    fun testRangeThenEverythingIncludeAppearanceWithoutDeletingBookmarksOrOtherPreferences() {
        val context = instrumentation.targetContext
        val name = "appearance-" + UUID.randomUUID()
        val settings = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val db = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).build()
        try {
            val dao = db.history()
            val store = HistoryStore.fromDatabase(db, settings)
            fun clear(from: Long, to: Long): Int {
                val result = LinkedBlockingQueue<Result<Int>>()
                store.clearHistory(from, to) { result.add(it) }
                return checkNotNull(result.poll(10, TimeUnit.SECONDS)).getOrThrow()
            }
            for (host in listOf("a.invalid", "b.invalid", "orphan.invalid")) {
                dao.writePart(HiddenPart("https://$host", "book", "P:0:1", 1))
                settings.edit().putString("linePageStyle:$host", "fixture").apply()
            }
            settings.edit().putInt("zoomSite:a.invalid", 125).putBoolean("downloads", true).apply()
            dao.visit(HistoryEntry("first", "https://a.invalid/book/1", "", 100))
            dao.visit(HistoryEntry("second", "https://b.invalid/book/2", "", 101))
            dao.visit(HistoryEntry("kept", "https://b.invalid/news", "", 102))
            dao.bookmark(Bookmark("https://a.invalid/book/1", "Fixture", 100))

            assertEquals(2, clear(100, 101))
            assertEquals(0, dao.hiddenPartsOnSite("https://a.invalid"))
            assertFalse(settings.contains("linePageStyle:a.invalid"))
            assertEquals(1, dao.hiddenPartsOnSite("https://b.invalid"))
            assertTrue(settings.contains("linePageStyle:b.invalid"))
            assertEquals(1, dao.hiddenPartsOnSite("https://orphan.invalid"))
            assertTrue(settings.contains("linePageStyle:orphan.invalid"))

            assertEquals(1, clear(Long.MIN_VALUE, Long.MAX_VALUE))
            assertEquals(0, dao.hiddenPartsOnSite("https://b.invalid"))
            assertEquals(0, dao.hiddenPartsOnSite("https://orphan.invalid"))
            assertEquals(setOf("zoomSite:a.invalid", "downloads"), settings.all.keys)
            assertEquals(125, settings.getInt("zoomSite:a.invalid", 0))
            assertTrue(settings.getBoolean("downloads", false))
            assertEquals("Fixture", dao.bookmarks("", 10).single().title)
        } finally {
            db.close()
            context.deleteSharedPreferences(name)
        }
    }
}
