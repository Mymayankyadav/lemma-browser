// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** Accepts an ownership change on the main thread that serializes configurations. */
internal class AuditCheckpoint(private val journal: NativeAuditJournal) {
    var route = journal.checkpoint()
        private set

    fun accept(preparedRevision: String, currentRevision: Long, candidate: String): Boolean {
        if (preparedRevision != currentRevision.toString()) return false
        if (route != candidate) {
            journal.acceptRoute(candidate)
            route = candidate
        }
        return true
    }
}

/** App-private denial outbox. Each row belongs to the stable route that created it. */
internal class NativeAuditJournal(context: Context, name: String) : SQLiteOpenHelper(
    context.applicationContext, File(context.noBackupFilesDir, name).absolutePath, null, 3,
) {
    override fun onCreate(db: SQLiteDatabase) {
        createOutbox(db)
        createCheckpoint(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Legacy rows lack an owner route. Retain them without assigning them to a new caller.
        if (oldVersion < 2) createOutbox(db)
        if (oldVersion < 3) createCheckpoint(db)
    }

    private fun createOutbox(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE audit_outbox (id INTEGER PRIMARY KEY, route TEXT NOT NULL, " +
            "epoch TEXT NOT NULL, request_id TEXT NOT NULL, method TEXT, source TEXT NOT NULL, " +
            "initiator TEXT, destination TEXT, reason TEXT NOT NULL, elapsed INTEGER NOT NULL, UNIQUE (route, request_id))")
        db.execSQL("CREATE INDEX audit_outbox_route ON audit_outbox (route, id)")
    }

    private fun createCheckpoint(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE audit_checkpoint (id INTEGER PRIMARY KEY, route TEXT NOT NULL)")
    }

    fun checkpoint(): String? = readableDatabase.rawQuery("SELECT route FROM audit_checkpoint WHERE id = 1", null).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    fun acceptRoute(route: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO audit_checkpoint (id, route) VALUES (1, ?)", arrayOf(route))
    }

    fun append(route: String, decision: NetworkDecision) {
        check(decision.phase == NetworkAuditPhase.DENIAL)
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
            NetworkAuditPhase.DENIAL, it.getString(6), it.getLong(7),
        )
    }

    fun acknowledge(route: String, requestId: String) {
        writableDatabase.delete("audit_outbox", "route = ? AND request_id = ?", arrayOf(route, requestId))
    }
}
