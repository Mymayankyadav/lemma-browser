// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.tabs.TabDatabase
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Compare the contents of every table in both live Personal Room stores, including empty tables. */
internal class B69RoomSnapshot(private val test: Instrumentation, private val context: Context) {
    private val before = tables()

    fun unchanged(step: String) {
        val after = tables()
        val changed = (before.keys + after.keys).filter { before[it] != after[it] }
        check(changed.isEmpty()) { "Private menu changed Personal tables after $step: $changed" }
    }

    private fun tables(): Map<String, Map<List<Any?>, Int>> {
        // Personal tab commits are synchronous. The history store has a writer queue, so fence it first.
        test.waitForIdleSync()
        val idle = CountDownLatch(1)
        HistoryStore.personal(context).readingList(false, "") { if (it.isSuccess) idle.countDown() }
        check(idle.await(15, TimeUnit.SECONDS)) { "The Personal history writer did not reach its read fence" }
        val result = mutableMapOf<String, Map<List<Any?>, Int>>()
        for (name in listOf(TabDatabase.FILE_NAME, "lemma-browsing.db")) {
            val file = File(context.noBackupFilesDir, name)
            check(file.isFile) { "Missing Room store $name" }
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name", null).use { names ->
                    while (names.moveToNext()) {
                        val table = names.getString(0)
                        val quoted = table.replace("\"", "\"\"")
                        db.rawQuery("SELECT * FROM \"$quoted\"", null).use { rows ->
                            val counts = mutableMapOf<List<Any?>, Int>()
                            while (rows.moveToNext()) {
                                val row = List(rows.columnCount) { i ->
                                    when (rows.getType(i)) {
                                        Cursor.FIELD_TYPE_NULL -> null
                                        Cursor.FIELD_TYPE_INTEGER -> rows.getLong(i)
                                        Cursor.FIELD_TYPE_FLOAT -> rows.getDouble(i)
                                        Cursor.FIELD_TYPE_BLOB -> rows.getBlob(i).toList()
                                        else -> rows.getString(i)
                                    }
                                }
                                counts[row] = counts.getOrDefault(row, 0) + 1
                            }
                            result["$name/$table"] = counts
                        }
                    }
                }
            }
        }
        for (required in listOf("open_tabs", "tab_groups", "history_visits", "bookmarks", "reading_list", "hidden_parts")) {
            check(result.keys.any { it.endsWith("/$required") }) { "No $required table was observed" }
        }
        return result
    }
}
