// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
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

private object AuditReceivers {
    private val worker by lazy { Handler(HandlerThread("Lemma audit outbox").apply { start() }.looper) }
    private val receivers = mutableMapOf<String, AuditReceiver>()

    @Synchronized
    fun register(context: Context, destination: AuditDestination): AuditReceiver {
        val receiver = receivers.getOrPut(destination.key) {
            AuditReceiver(context.applicationContext, destination.key, destination.sink, worker)
        }
        receiver.sink = destination.sink
        worker.post(receiver::drain)
        return receiver
    }
}

private class AuditReceiver(
    context: Context, private val route: String, initialSink: NetworkAudit, private val worker: Handler,
) {
    @Volatile var sink = initialSink
    private val main = Handler(Looper.getMainLooper())
    private val journal = NativeAuditJournal(context, OWNER_AUDIT_JOURNAL)
    private val pending = linkedMapOf<String, Pair<NetworkDecision, Messenger?>>()
    private val retry = Runnable(::drain)
    private var delivering = false
    private val writer = Messenger(Handler(worker.looper, ::receive))
    private val recorder = NetworkAudit { sink.record(it) }.endpoint()

    fun endpoint() = Bundle().apply {
        putString("route", route)
        putBinder("record", recorder)
        putBinder("stage", writer.binder)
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
        val next = try {
            journal.first(route)
        } catch (_: RuntimeException) {
            worker.postDelayed(retry, RETRY_MS)
            return
        } ?: return
        delivering = true
        main.post {
            val recorded = runCatching { sink.record(next) }.isSuccess
            worker.post {
                delivering = false
                val removed = recorded && runCatching { journal.acknowledge(route, next.requestId) }.isSuccess
                if (removed) drain() else worker.postDelayed(retry, RETRY_MS)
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
