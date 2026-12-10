// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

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
    context.applicationContext, File(context.noBackupFilesDir, name).absolutePath, null, 4,
), Closeable {
    // SQLiteOpenHelper did not implement AutoCloseable before API 29. Declare
    // Closeable here so replay's .use cleanup also works on API 26–28.
    private val replaySignal = if (name in GUARD_AUDIT_JOURNALS)
        File(context.noBackupFilesDir, "$name-pulse") else null

    init {
        // Older platforms reject row-returning PRAGMAs in per-connection SQL.
        // This helper uses their single connection (including compatibility WAL).
        // Keep it so a guard's no-wait PRAGMA cannot be lost through idle eviction.
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 27 && Build.VERSION.SDK_INT < 35) setIdleConnectionTimeout(Long.MAX_VALUE)
    }

    fun useImmediateLockAttempts() {
        // Guard callbacks must not wait behind another process's SQLite writer.
        // The owner handoff is already queued; a failed local attempt stays in
        // the retry queue. Install/migration keeps its normal initialization.
        val db = writableDatabase
        if (Build.VERSION.SDK_INT >= 35) db.execPerConnectionSQL("PRAGMA busy_timeout=0", null)
        else db.rawQuery("PRAGMA busy_timeout=0", null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        // SQLiteOpenHelper reads user_version before taking the migration lock.
        // Another process may have initialized this file while we waited.
        if (db.version == 0) {
            createOutbox(db)
            createCheckpoint(db)
        }
        if (db.version < 4) createReceipts(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (db.version >= newVersion) return
        // Legacy rows lack an owner route. Retain them without assigning them to a new caller.
        if (oldVersion < 2) createOutbox(db)
        if (oldVersion < 3) createCheckpoint(db)
        if (oldVersion < 4) createReceipts(db)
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

    private fun createReceipts(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS audit_receipts (route TEXT NOT NULL, request_id TEXT NOT NULL, " +
            "PRIMARY KEY (route, request_id))")
    }

    fun checkpoint(): String? = readableDatabase.rawQuery("SELECT route FROM audit_checkpoint WHERE id = 1", null).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    fun acceptRoute(route: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO audit_checkpoint (id, route) VALUES (1, ?)", arrayOf(route))
    }

    fun append(route: String, decision: NetworkDecision) {
        check(decision.phase == NetworkAuditPhase.DENIAL)
        val db = writableDatabase
        var signalFailure: IOException? = null
        // Open before the commit and close after it. A process exit closes this
        // descriptor too, including an exit immediately after SQLite commits.
        // Only guard journals pulse: importing into the owner outbox cannot
        // recursively wake replay when a fallback acknowledgment is failing.
        val signal = try { replaySignal?.let { FileOutputStream(it, true) } } catch (failure: IOException) {
            signalFailure = failure
            null
        }
        // Keep the receipt after removing a delivered row. A delayed sender may
        // retry that ID after process restart; it must not create a second delivery.
        // execSQL also propagates write failures instead of returning insert's -1.
        try {
            db.execSQL("INSERT OR IGNORE INTO audit_outbox " +
                "(route, epoch, request_id, method, source, initiator, destination, reason, elapsed) " +
                "SELECT ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE NOT EXISTS " +
                "(SELECT 1 FROM audit_receipts WHERE route = ? AND request_id = ?)", arrayOf(
                    route, decision.epoch, decision.requestId, decision.method, decision.source,
                    decision.initiator, decision.destination, decision.reason, decision.elapsedMs, route, decision.requestId,
                ))
        } finally {
            try { signal?.close() } catch (failure: IOException) { signalFailure = failure }
        }
        // Retain the sender's retry if notification failed, even though the row
        // is already durable. Receipt deduplication makes that retry harmless.
        signalFailure?.let { throw IllegalStateException("Could not signal the committed audit", it) }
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
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR IGNORE INTO audit_receipts (route, request_id) VALUES (?, ?)", arrayOf(route, requestId))
            db.delete("audit_outbox", "route = ? AND request_id = ?", arrayOf(route, requestId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
