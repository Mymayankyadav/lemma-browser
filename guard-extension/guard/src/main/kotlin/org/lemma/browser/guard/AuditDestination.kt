// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.Context
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.atomic.AtomicBoolean
import org.mozilla.geckoview.GeckoResult

/** Reuse the same non-identifying key for the same logical sink after an app restart. */
class AuditDestination(val key: String, internal val sink: NetworkAudit) {
    init {
        require(AUDIT_ROUTE.matches(key)) { "Invalid audit destination key" }
    }

    /** Resumes this destination's pending audits without opening a guarded page. */
    fun resume(context: Context) {
        AuditReceivers.register(context, this)
    }
}

internal val AUDIT_ROUTE = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}")

internal fun AuditDestination.endpoint(context: Context): Bundle = AuditReceivers.register(context, this).endpoint()

internal class AuditChannel(bundle: Bundle) {
    val route = checkNotNull(bundle.getString("route")).also { require(AUDIT_ROUTE.matches(it)) }
    private val receiver = checkNotNull(bundle.getBinder("record"))
    private val writer = Messenger(checkNotNull(bundle.getBinder("stage")))

    fun record(decision: NetworkDecision): GeckoResult<Unit> =
        GuardChannel.call(receiver, GuardChannel.RECORD, decision.bundle()).map { Unit }

    fun stage(decision: NetworkDecision): GeckoResult<Unit> {
        val result = GeckoResult<Unit>()
        val main = Handler(Looper.getMainLooper())
        var pending = true
        val timeout = Runnable {
            pending = false
            result.completeExceptionally(IllegalStateException("Audit outbox did not acknowledge the write"))
        }
        val reply = Messenger(Handler(main.looper) { message ->
            if (message.sendingUid == Process.myUid() && pending) {
                pending = false
                main.removeCallbacks(timeout)
                if (message.what == STORED) result.complete(Unit)
                else result.completeExceptionally(IllegalStateException("Audit outbox unavailable"))
            }
            true
        })
        try {
            // Messenger copies the denial to the owner process before returning to the guard.
            writer.send(Message.obtain(null, STAGE).apply {
                replyTo = reply
                data = decision.bundle()
            })
            main.postDelayed(timeout, 5_000)
        } catch (failure: Exception) {
            result.completeExceptionally(failure)
        }
        return result
    }
}

private const val STAGE = 1
private const val STORED = 2
private const val RETRY_MS = 250L
internal const val OWNER_AUDIT_JOURNAL = "lemma-owner-audit.sqlite"
internal val GUARD_AUDIT_JOURNALS = listOf(
    "lemma-drive-audit.sqlite", "lemma-recipe-audit.sqlite", "lemma-drive-delivery.sqlite", "lemma-payment-delivery.sqlite",
    "lemma-research-audit.sqlite", "lemma-provenance-audit.sqlite",
)

private object AuditReceivers {
    private val worker by lazy { Handler(HandlerThread("Lemma audit outbox").apply { start() }.looper) }
    private val fallbackWorker by lazy { Handler(HandlerThread("Lemma audit fallback replay").apply { start() }.looper) }
    private val receivers = mutableMapOf<String, AuditReceiver>()
    private val watchers = mutableMapOf<String, FileObserver>()

    @Synchronized
    fun register(context: Context, destination: AuditDestination): AuditReceiver {
        watch(context)
        val receiver = receivers.getOrPut(destination.key) {
            AuditReceiver(context.applicationContext, destination.key, destination.sink, worker, fallbackWorker)
        }
        receiver.sink = destination.sink
        receiver.resume()
        return receiver
    }

    @Suppress("DEPRECATION")
    private fun watch(context: Context) {
        val directory = context.noBackupFilesDir.absolutePath
        if (directory in watchers) return
        val queued = AtomicBoolean()
        // SQLite is shared by the app's isolated browser processes. Observe its
        // commits so a resumed sink also receives later fallback writes, without
        // opening a page or polling an idle journal for the lifetime of the app.
        val observer = object : FileObserver(directory,
            FileObserver.MODIFY or FileObserver.DELETE or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null) return
                // WAL page writes precede commit publication. A dedicated
                // descriptor closes after append commits (or its process exits).
                val pulse = GUARD_AUDIT_JOURNALS.any { path == "$it-pulse" }
                if (pulse) {
                    if (event and FileObserver.CLOSE_WRITE == 0) return
                } else {
                    if (event and FileObserver.CLOSE_WRITE != 0) return
                    // Closing the last WAL reader can delete an empty WAL without
                    // committing anything. Reopening it on DELETE creates an idle loop.
                    if (path.endsWith("-wal") && event and FileObserver.DELETE != 0) return
                    if ((GUARD_AUDIT_JOURNALS + OWNER_AUDIT_JOURNAL).none {
                        path == it || path == "$it-journal" || path == "$it-wal"
                    }) return
                }
                if (!queued.compareAndSet(false, true)) return
                worker.post {
                    queued.set(false)
                    val current = synchronized(AuditReceivers) { receivers.values.toList() }
                    current.forEach(AuditReceiver::resume)
                }
            }
        }
        watchers[directory] = observer
        observer.startWatching()
    }
}

private class AuditReceiver(
    private val context: Context, private val route: String, initialSink: NetworkAudit, private val worker: Handler,
    private val fallbackWorker: Handler,
) {
    @Volatile var sink = initialSink
    private val main = Handler(Looper.getMainLooper())
    private val journal = NativeAuditJournal(context, OWNER_AUDIT_JOURNAL)
    private val pending = linkedMapOf<String, Pair<NetworkDecision, Messenger?>>()
    private val retry = Runnable(::drain)
    private val replayScheduled = AtomicBoolean()
    private val replay = Runnable {
        replayScheduled.set(false)
        importFallbacks()
    }
    private var delivering = false
    private val writer = Messenger(Handler(worker.looper, ::receive))
    private val recorder = NetworkAudit { sink.record(it) }.endpoint()

    fun endpoint() = Bundle().apply {
        putString("route", route)
        putBinder("record", recorder)
        putBinder("stage", writer.binder)
    }

    fun resume() {
        worker.post(::drain)
        scheduleReplay()
    }

    private fun scheduleReplay(delay: Long = 0) {
        if (replayScheduled.compareAndSet(false, true)) fallbackWorker.postDelayed(replay, delay)
    }

    private fun importFallbacks() {
        var retryNeeded = false
        for (name in GUARD_AUDIT_JOURNALS) {
            if (!File(context.noBackupFilesDir, name).isFile) continue
            try {
                NativeAuditJournal(context, name).use { fallback ->
                    while (true) {
                        val decision = fallback.first(route) ?: break
                        journal.append(route, decision)
                        worker.post(::drain)
                        // A fallback failure must never hold up the independent
                        // owner writer or a row already committed to its outbox.
                        fallback.acknowledge(route, decision.requestId)
                    }
                }
            } catch (_: RuntimeException) {
                retryNeeded = true
            }
        }
        if (retryNeeded) scheduleReplay(RETRY_MS)
    }

    private fun receive(message: Message): Boolean {
        if (message.what != STAGE || message.sendingUid != Process.myUid()) return true
        val decision = message.data.decision()
        if (decision.phase != NetworkAuditPhase.DENIAL) return true
        pending[decision.requestId] = decision to message.replyTo
        drain()
        return true
    }

    fun drain() {
        worker.removeCallbacks(retry)
        try {
            val writes = pending.entries.iterator()
            while (writes.hasNext()) {
                val (decision, reply) = writes.next().value
                journal.append(route, decision)
                writes.remove()
                reply?.sendStatus(STORED)
            }
        } catch (_: RuntimeException) {
            // Pending writes still belong to this process after the guarded process exits.
            worker.postDelayed(retry, RETRY_MS)
            return
        }
        if (delivering) return
        // The same logical sink can resume in two app processes. Serialize the
        // read/callback/receipt across them; process death releases the OS lock.
        val lease = try { AuditDeliveryLease.acquire(context, route) } catch (_: Exception) { null }
        if (lease == null) {
            worker.postDelayed(retry, RETRY_MS)
            return
        }
        val next = try {
            journal.first(route)
        } catch (_: RuntimeException) {
            lease.close()
            worker.postDelayed(retry, RETRY_MS)
            return
        }
        if (next == null) {
            lease.close()
            return
        }
        delivering = true
        main.post {
            val recorded = runCatching { sink.record(next) }.isSuccess
            worker.post {
                val removed = recorded && runCatching { journal.acknowledge(route, next.requestId) }.isSuccess
                lease.close()
                delivering = false
                if (removed) drain() else worker.postDelayed(retry, RETRY_MS)
            }
        }
    }
}

private class AuditDeliveryLease(private val channel: FileChannel, private val lock: FileLock) : AutoCloseable {
    override fun close() {
        try { lock.release() } finally { channel.close() }
    }

    companion object {
        fun acquire(context: Context, route: String): AuditDeliveryLease? {
            val channel = RandomAccessFile(File(context.noBackupFilesDir, "lemma-audit-$route.lock"), "rw").channel
            try {
                val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (lock != null) return AuditDeliveryLease(channel, lock)
                channel.close()
                return null
            } catch (failure: Exception) {
                channel.close()
                throw failure
            }
        }
    }
}

private fun Messenger.sendStatus(what: Int) {
    try {
        send(Message.obtain(null, what))
    } catch (_: RemoteException) {
        // The saved record is still available to its route when the sender has exited.
    }
}
