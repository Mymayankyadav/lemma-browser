// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.room.Room
import org.lemma.browser.shell.features.geckoWebAddress
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

data class HistorySuggestion(val address: String, val title: String, val bookmarked: Boolean)

/** The personal shell shares one writer queue, including across activity recreation. */
class HistoryStore private constructor(private val dao: HistoryDao) {
    private val disk = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    internal fun visit(address: String, title: String, failed: () -> Unit): String? {
        val safeAddress = historyAddress(address) ?: return null
        val entry = HistoryEntry(UUID.randomUUID().toString(), safeAddress, title.take(512), System.currentTimeMillis())
        query({ visit(entry) }) { if (it.isFailure) failed() }
        return entry.id
    }

    internal fun title(visitId: String, title: String) = query({ updateTitle(visitId, title.take(512)) }) { }

    internal fun <T> query(operation: HistoryDao.() -> T, finished: (Result<T>) -> Unit) {
        disk.execute {
            val result = try {
                Result.success(dao.operation())
            } catch (error: RuntimeException) {
                Result.failure(error)
            }
            ui.post { finished(result) }
        }
    }

    /** The on-device job uses the same serialized reader as the shell. */
    fun recent(since: Long, limit: Int, finished: (Result<List<HistoryEntry>>) -> Unit) =
        query({ recent(since, limit) }, finished)

    companion object {
        @Volatile private var instance: HistoryStore? = null

        fun personal(context: Context): HistoryStore = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                val path = File(app.noBackupFilesDir, "lemma-browsing.db").absolutePath
                HistoryStore(Room.databaseBuilder(app, HistoryDatabase::class.java, path).build().history())
                    .also { instance = it }
            }
        }
    }
}

internal fun historyAddress(address: String): String? = geckoWebAddress(address)?.toASCIIString()?.takeIf { it.length <= 8192 }

internal fun suggestions(dao: HistoryDao, text: String, limit: Int): List<HistorySuggestion> {
    val bookmarks = dao.bookmarks(text, limit).map { HistorySuggestion(it.address, it.title, true) }
    if (bookmarks.size >= limit) return bookmarks
    val visits = dao.suggest(text, limit).map { HistorySuggestion(it.address, it.title, false) }
    return (bookmarks + visits).distinctBy(HistorySuggestion::address).take(limit)
}
