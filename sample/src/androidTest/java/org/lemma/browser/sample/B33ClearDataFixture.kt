// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.library.BrowsingDataStorage
import org.lemma.browser.shell.library.ClearBrowsingData
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataResult
import org.lemma.browser.shell.library.ClearDataType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Runs the actual serialized HistoryStore deletion against a real, isolated Room database. */
object B33ClearDataFixture {
    @JvmStatic fun lastHour(context: Context, instrumentation: Instrumentation) {
        val database = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).build()
        try {
            val now = 1_800_000_000_000L
            val since = now - 3_600_000L
            val dao = database.history()
            for ((id, timestamp) in listOf("old" to since - 1, "boundary" to since,
                "recent" to now - 1, "now" to now, "future" to now + 1)) {
                dao.visit(HistoryEntry(id, "https://fixture.example.invalid/$id", id, timestamp))
            }
            dao.bookmark(Bookmark("https://fixture.example.invalid/bookmark", "Kept bookmark", since))
            val finished = CountDownLatch(1)
            val result = AtomicReference<Result<ClearDataResult>>()
            var geckoTouched = false
            instrumentation.runOnMainSync {
                val clear = ClearBrowsingData(
                    HistoryStore.fromDatabase(database),
                    removeDownloads = { _, _, done -> done(Result.success(0)) },
                    clearTabs = { _, _ -> 0 },
                    storage = BrowsingDataStorage { _, done -> geckoTouched = true; done(Result.success(0)) },
                    now = { now },
                )
                clear.clearData(ClearDataRange.LAST_HOUR,
                    setOf(ClearDataType.HISTORY, ClearDataType.COOKIES, ClearDataType.CACHE)) {
                    result.set(it)
                    finished.countDown()
                }
            }
            assertTrue("Delete the last hour did not finish", finished.await(10, TimeUnit.SECONDS))
            val report = result.get().getOrThrow()
            assertEquals(setOf("old", "future"), dao.search("", 20).map { it.id }.toSet())
            assertEquals(setOf(ClearDataType.HISTORY), report.cleared)
            assertEquals(3, report.removedRows[ClearDataType.HISTORY])
            assertEquals(setOf(ClearDataType.COOKIES, ClearDataType.CACHE), report.allTimeOnly)
            assertFalse("A short range must never clear all Gecko cookies or cache", geckoTouched)
            assertEquals(1, dao.bookmarks("", 20).size)
        } finally {
            database.close()
        }
    }
}
