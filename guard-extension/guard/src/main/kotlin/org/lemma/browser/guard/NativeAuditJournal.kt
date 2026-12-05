// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** App-private denial outbox. Each row belongs to the stable route that created it. */
internal class NativeAuditJournal(context: Context, name: String) : SQLiteOpenHelper(
    context.applicationContext, File(context.noBackupFilesDir, name).absolutePath, null, 2,
) {
    override fun onCreate(db: SQLiteDatabase) {
        createOutbox(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Legacy rows lack an owner route. Retain them without assigning them to a new caller.
        if (oldVersion == 1 && newVersion == 2) createOutbox(db) else error("Unknown audit journal version")
    }

    private fun createOutbox(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE audit_outbox (id INTEGER PRIMARY KEY, route TEXT NOT NULL, " +
            "epoch TEXT NOT NULL, request_id TEXT NOT NULL, method TEXT, source TEXT NOT NULL, " +
            "initiator TEXT, destination TEXT, reason TEXT NOT NULL, elapsed INTEGER NOT NULL, UNIQUE (route, request_id))")
        db.execSQL("CREATE INDEX audit_outbox_route ON audit_outbox (route, id)")
    }

    fun append(route: String, decision: NetworkDecision) {
        check(!decision.allowed)
        writableDatabase.insertWithOnConflict("audit_outbox", null, ContentValues().apply {
            put("route", route)
            put("epoch", decision.epoch)
            put("request_id", decision.requestId)
            put("method", decision.method)
            put("source", decision.source)
            put("initiator", decision.initiator)
            put("destination", decision.destination)
            put("reason", decision.reason)
            put("elapsed", decision.elapsedMs)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun first(route: String): NetworkDecision? = readableDatabase.rawQuery(
        "SELECT epoch, request_id, method, source, initiator, destination, reason, elapsed " +
            "FROM audit_outbox WHERE route = ? ORDER BY id LIMIT 1", arrayOf(route),
    ).use {
        if (!it.moveToFirst()) null else NetworkDecision(
            it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5),
            false, it.getString(6), it.getLong(7),
        )
    }

    fun acknowledge(route: String, requestId: String) {
        writableDatabase.delete("audit_outbox", "route = ? AND request_id = ?", arrayOf(route, requestId))
    }
}
