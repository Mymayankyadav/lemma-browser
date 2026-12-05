// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** App-private, process-specific outbox for denials that never reached webRequest. */
internal class NativeAuditJournal(context: Context, name: String) : SQLiteOpenHelper(
    context.applicationContext, File(context.noBackupFilesDir, name).absolutePath, null, 1,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE denial (id INTEGER PRIMARY KEY, epoch TEXT NOT NULL, " +
            "request_id TEXT NOT NULL, reason TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unknown native audit journal version")

    fun append(decision: NetworkDecision) {
        writableDatabase.insertOrThrow("denial", null, ContentValues().apply {
            put("epoch", decision.epoch)
            put("request_id", decision.requestId)
            put("reason", decision.reason)
        })
    }

    fun first(): Pair<Long, NetworkDecision>? = readableDatabase.rawQuery(
        "SELECT id, epoch, request_id, reason FROM denial ORDER BY id LIMIT 1", null,
    ).use {
        if (!it.moveToFirst()) null else it.getLong(0) to NetworkDecision(
            it.getString(1), it.getString(2), null, "navigation", null, null, false, it.getString(3), 0,
        )
    }

    fun acknowledge(id: Long) {
        writableDatabase.delete("denial", "id = ?", arrayOf(id.toString()))
    }
}
