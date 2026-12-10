// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.HistoryTopic
import org.lemma.browser.shell.library.B33LibraryUi
import org.lemma.browser.shell.library.ClearBrowsingData
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataType
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33LargeHistoryFixture {
    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val name = "b33-large-${UUID.randomUUID()}.db"
        val database = Room.databaseBuilder(activity, HistoryDatabase::class.java, name).build()
        var surface: AutoCloseable? = null
        try {
            val dao = database.history()
            val prefix = "https://fixture.invalid/" + "a".repeat(4096)
            database.runInTransaction {
                repeat(40_000) { id -> dao.visit(HistoryEntry("visit-$id", "$prefix/$id", "Large history", id.toLong())) }
            }
            val store = HistoryStore.fromDatabase(database)
            val pages = LinkedBlockingQueue<Int>()
            store.historyPage("", 200) { pages.add(it.getOrThrow().entries.size) }
            assertEquals(200, pages.poll(15, TimeUnit.SECONDS))
            val topics = LinkedBlockingQueue<HistoryTopic.Page>()
            store.historyTopicPage("", 200) { topics.add(it.getOrThrow()) }
            val topicPage = checkNotNull(topics.poll(15, TimeUnit.SECONDS))
            assertEquals(1, topicPage.topics.size)
            assertEquals(40_000, topicPage.topics.single().pageCount)
            assertEquals(200, topicPage.topics.single().entries.size)
            assertTrue(topicPage.hasMore)
            val cleared = LinkedBlockingQueue<Int>()
            instrumentation.runOnMainSync {
                val clear = ClearBrowsingData(store, { _, _, done -> done(Result.success(0)) }, { _, _ -> 0 })
                surface = B33LibraryUi.showHistory(activity, store) {
                    clear.clearData(ClearDataRange.ALL_TIME, setOf(ClearDataType.HISTORY)) {
                        cleared.add(it.getOrThrow().removedRows.getValue(ClearDataType.HISTORY))
                    }
                }
            }
            B33DownloadFixture.control(activity, instrumentation, "Older visits", click = true)
            B33DownloadFixture.control(activity, instrumentation, "More options", click = true)
            B33DownloadFixture.control(activity, instrumentation, "Group by topic", click = true)
            B33DownloadFixture.control(activity, instrumentation, "History page 2 · Topics across history")
            B33DownloadFixture.control(activity, instrumentation, "Large history · 40000 pages")
            B33DownloadFixture.control(activity, instrumentation, "Next page", click = true)
            B33DownloadFixture.control(activity, instrumentation, "History page 3 · Topics across history")
            B33DownloadFixture.control(activity, instrumentation, "Large history · 40000 pages")
            B33DownloadFixture.control(activity, instrumentation, "Previous page", click = true)
            B33DownloadFixture.control(activity, instrumentation, "History page 2 · Topics across history")
            B33DownloadFixture.control(activity, instrumentation, "More options", click = true)
            B33DownloadFixture.control(activity, instrumentation, "Group by day", click = true)
            B33DownloadFixture.control(activity, instrumentation, "Newer visits", click = true)
            B33DownloadFixture.control(activity, instrumentation, "History page 1")
            B33DownloadFixture.control(activity, instrumentation, "More options", click = true)
            B33DownloadFixture.control(activity, instrumentation, "Delete browsing data", click = true)
            assertEquals(40_000, cleared.poll(20, TimeUnit.SECONDS))
            database.openHelper.readableDatabase.query("SELECT count(*) FROM history_visits").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        } finally {
            instrumentation.runOnMainSync { surface?.close() }
            database.close()
            activity.deleteDatabase(name)
        }
    }
}
