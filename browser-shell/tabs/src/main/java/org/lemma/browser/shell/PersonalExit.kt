// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/** One owner per Personal tray. The small mark lives beside the tab store and never enters backups. */
internal class PersonalExit private constructor(context: Context, snapshot: TabSnapshot) : AutoCloseable {
    private val file = AtomicFile(File(context.noBackupFilesDir, "line-personal-open"))
    private val missing = MissingAddresses()
    private val mark = CrashMark(
        process, Process.myPid(),
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1),
        System.currentTimeMillis(), emptyMap(),
    )
    private var offer: CrashRestore?

    fun take(): CrashRestore? = offer.also { offer = null }

    init {
        val prior = read()
        owner = this
        offer = if (write()) CrashRestore.offer(prior, mark, Build.VERSION.SDK_INT >= 30, snapshot) { pid ->
            if (Build.VERSION.SDK_INT >= 30) lastExit(context, pid) else null
        } else null
    }

    private fun read(): CrashMark? = try {
        DataInputStream(file.openRead()).use { input ->
            val previous = input.readUTF()
            val pid = input.readInt()
            val boot = input.readInt()
            val opened = input.readLong()
            val count = input.readInt().takeIf { it in 0..MAX_TABS } ?: return null
            val lost = buildMap {
                repeat(count) {
                    val id = input.readUTF()
                    val visit = input.readUTF().takeIf(String::isNotEmpty)
                    put(id, visit)
                }
            }
            CrashMark(previous, pid, boot, opened, lost)
        }
    } catch (_: IOException) {
        null
    }

    private fun write(): Boolean {
        if (owner !== this) return false
        val raw = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            val out = DataOutputStream(raw)
            out.writeUTF(mark.process)
            out.writeInt(mark.pid)
            out.writeInt(mark.boot)
            out.writeLong(mark.opened)
            val ids = missing.snapshot()
            out.writeInt(ids.size)
            ids.forEach { (id, visit) -> out.writeUTF(id); out.writeUTF(visit.orEmpty()) }
            out.flush()
            file.finishWrite(raw)
            true
        } catch (_: IOException) {
            file.failWrite(raw)
            false
        }
    }

    fun saved(snapshot: TabSnapshot, store: PersonalTabStore) {
        if (missing.save(snapshot, store::tooLongForRestore)) write()
    }

    fun visit(id: String, visit: String?) {
        if (missing.visit(id, visit)) write()
    }

    override fun close() {
        if (owner !== this) return
        owner = null
        file.delete()
    }

    companion object {
        private val process = UUID.randomUUID().toString()
        private var owner: PersonalExit? = null

        fun start(context: Context, snapshot: TabSnapshot): PersonalExit? = try {
            PersonalExit(context.applicationContext, snapshot)
        } catch (_: SecurityException) {
            null
        }

        @android.annotation.TargetApi(30)
        private fun lastExit(context: Context, pid: Int): PriorExit? {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val entry = try {
                manager.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull()
            } catch (_: RuntimeException) {
                null
            } ?: return null
            if (entry.processName != Application.getProcessName()) return null
            val interrupted = when (entry.reason) {
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_SIGNALED,
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> true
                else -> false
            }
            return PriorExit(entry.pid, entry.timestamp, interrupted)
        }
    }
}
