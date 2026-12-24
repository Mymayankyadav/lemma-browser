// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.companion.PrivateReply

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import java.lang.ref.WeakReference
import org.lemma.browser.shell.companion.PrivateThread

data class PrivateCompanionTab(val ref: String, val version: Int) {
    internal fun valid() = ref.isNotBlank() && ref.length <= 128 && version > 0
}

enum class PrivateCompanionEventKind { MESSAGE, ASK_PAGE, SELECTION, ANSWER, NEW_TASK }

/** No generated toString containing the owner's text. Never serialize outside the live Binder. */
class PrivateCompanionEvent internal constructor(
    val kind: PrivateCompanionEventKind,
    val text: String,
    val transient: Boolean,
    val context: String? = null,
    val origin: String? = null,
)

/** The per-binding gate, also used by the JVM tests. A revoked lease cannot be reopened. */
internal class PrivateCompanionLease(private val uid: Int, val tab: PrivateCompanionTab) {
    private var open = tab.valid()
    private val thread = PrivateThread()

    @Synchronized
    fun accepts(callerUid: Int, current: PrivateCompanionTab): Boolean =
        open && uid == callerUid && tab == current

    @Synchronized
    fun append(callerUid: Int, current: PrivateCompanionTab, event: PrivateCompanionEvent): Boolean {
        return accepts(callerUid, current) && thread.append(event)
    }

    @Synchronized
    fun snapshot(callerUid: Int, current: PrivateCompanionTab): List<PrivateCompanionEvent>? =
        if (accepts(callerUid, current)) thread.snapshot() else null

    @Synchronized
    fun revoke() {
        open = false
        thread.clear()
    }

    companion object {
        const val MAX_TEXT = PrivateThread.MAX_TEXT
        const val MAX_EVENTS = PrivateThread.MAX_EVENTS
    }
}

/** The visible tab owns exactly one lease; changing or withdrawing visibility retires it. */
internal class PrivateCompanionBinding<T : AutoCloseable> {
    var tab: PrivateCompanionTab? = null
        private set
    var current: T? = null
        private set

    fun select(next: PrivateCompanionTab?, connect: (PrivateCompanionTab) -> T) {
        if (tab == next) return
        clear()
        if (next != null) {
            tab = next
            current = connect(next)
        }
    }

    fun clear() {
        val old = current
        current = null
        tab = null
        old?.close()
    }
}

internal object PrivateCompanionWire {
    const val SERVICE = "org.lemma.browser.shell.PrivateCompanionService"
    const val TAB = "org.lemma.browser.shell.PrivateCompanionTab"
    const val CLIENT = "org.lemma.browser.shell.PrivateCompanionClient"
    const val VISIBILITY = "org.lemma.browser.shell.PrivateCompanionVisibility"
    const val OPEN = IBinder.FIRST_CALL_TRANSACTION
    const val PREPARE = OPEN + 1
    const val CANCEL = OPEN + 2
    const val READY = IBinder.FIRST_CALL_TRANSACTION
    const val CONSUME = IBinder.FIRST_CALL_TRANSACTION
    const val SEND = IBinder.FIRST_CALL_TRANSACTION
    const val CLOSE = SEND + 1
    const val SNAPSHOT = SEND + 2
    const val AUTHORIZE = SEND + 3
    const val LIVE_VIEW = SEND + 4

    fun writeTab(parcel: Parcel, tab: PrivateCompanionTab) {
        parcel.writeString(tab.ref)
        parcel.writeInt(tab.version)
    }

    fun readTab(parcel: Parcel): PrivateCompanionTab? =
        parcel.readString()?.let { PrivateCompanionTab(it, parcel.readInt()) }?.takeIf { it.valid() }

    fun writeEvent(parcel: Parcel, event: PrivateCompanionEvent) {
        parcel.writeInt(event.kind.ordinal)
        parcel.writeInt(if (event.transient) 1 else 0)
        parcel.writeString(event.text)
        parcel.writeString(event.context)
        parcel.writeString(event.origin)
    }

    fun readEvent(parcel: Parcel): PrivateCompanionEvent? {
        val kind = PrivateCompanionEventKind.entries.getOrNull(parcel.readInt()) ?: return null
        val transient = parcel.readInt() == 1
        val text = parcel.readString() ?: return null
        return PrivateCompanionEvent(kind, text, transient, parcel.readString(), parcel.readString())
    }

    fun <T> exchange(
        binder: IBinder, descriptor: String, code: Int,
        write: (Parcel) -> Unit, read: (Parcel) -> T,
    ): T? {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            request.writeInterfaceToken(descriptor)
            write(request)
            if (!binder.transact(code, request, reply, 0)) return null
            reply.readException()
            read(reply)
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            request.recycle()
            reply.recycle()
        }
    }
}

/**
 * Private-process client. Call on the activity's main thread. A visibility loss must call close()
 * synchronously, before detaching the tab. Never reuse a bridge after a disconnected binding.
 */
internal class PrivateCompanionBridge(
    context: Context,
    val tab: PrivateCompanionTab,
    private val onLost: () -> Unit,
    private val onReady: () -> Unit,
) : AutoCloseable {
    private val app = context.applicationContext
    private var preparing: IBinder? = null
    private val token = Client(this)

    // Holding a retired identity must not keep the old tray or its host alive.
    private class Client(owner: PrivateCompanionBridge) : Binder() {
        private val bridge = WeakReference(owner)
        private val ui = Handler(Looper.getMainLooper())

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PrivateCompanionWire.READY) return super.onTransact(code, data, reply, flags)
            if (Binder.getCallingUid() != Process.myUid()) return false
            data.enforceInterface(PrivateCompanionWire.CLIENT)
            if (data.dataAvail() != 0) return false
            return ui.post { bridge.get()?.openPrepared() }
        }
    }

    private var endpoint: IBinder? = null
    private var bound = false
    private var closed = false
    val ready: Boolean get() = !closed && endpoint != null
    var canStartTask = false
        private set

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (closed || !bound) return
            preparing = service
            val accepted = PrivateCompanionWire.exchange(service, PrivateCompanionWire.SERVICE,
                PrivateCompanionWire.PREPARE, { it.writeStrongBinder(token) }, { it.readInt() == 1 })
            if (accepted != true) lost()
        }

        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) = lost()
    }

    private fun openPrepared() {
        val service = preparing ?: return
        if (closed || !bound || !PrivateTabsActivity.admitsCompanion(this)) return lost()
        // No posted work between the live UI check, publication and OPEN. The
        // permission expires on return even if the peer never consumes it.
        endpoint = admission.duringOpen(Process.myPid(), tab, token) {
            PrivateCompanionWire.exchange(service, PrivateCompanionWire.SERVICE,
                PrivateCompanionWire.OPEN, { request ->
                    PrivateCompanionWire.writeTab(request, tab)
                    request.writeStrongBinder(token)
                }, { reply ->
                    reply.readStrongBinder().also { canStartTask = reply.readInt() == 1 }
                })
        }
        if (endpoint == null) return lost()
        preparing = null
        onReady()
    }

    companion object {
        private val admission = PrivateCompanionAdmission<IBinder>()

        /** Only the Android-resolved verifier consumes a pending proof. */
        internal fun consume(pid: Int, tab: PrivateCompanionTab, client: IBinder): Boolean =
            admission.consume(pid, tab, client)
    }

    fun bind(): Boolean {
        if (closed || !tab.valid()) return false
        if (bound) return true
        bound = try {
            app.bindService(Intent(app, PrivateCompanionService::class.java), connection, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        }
        if (!bound) closed = true
        return bound
    }

    fun send(current: PrivateCompanionTab, kind: PrivateCompanionEventKind, text: String,
             context: String? = null, origin: String? = null): Boolean {
        if (closed || current != tab || text.isBlank() || text.length > PrivateCompanionLease.MAX_TEXT) return false
        val target = endpoint ?: return false
        return PrivateCompanionWire.exchange(target, PrivateCompanionWire.TAB, PrivateCompanionWire.SEND,
            { request ->
                PrivateCompanionWire.writeTab(request, current)
                PrivateCompanionWire.writeEvent(request, PrivateCompanionEvent(kind, text, transient = true, context = context, origin = origin))
            }, { it.readInt() == 1 }) == true
    }

    fun authorizePage(current: PrivateCompanionTab, origin: String): Boolean {
        if (closed || current != tab) return false
        val target = endpoint ?: return false
        return PrivateCompanionWire.exchange(target, PrivateCompanionWire.TAB, PrivateCompanionWire.AUTHORIZE,
            { request ->
                PrivateCompanionWire.writeTab(request, current)
                request.writeString(origin)
            }, { it.readInt() == 1 }) == true
    }

    fun snapshot(current: PrivateCompanionTab): List<PrivateCompanionEvent>? = view(current, false)?.events

    class Snapshot(val events: List<PrivateCompanionEvent>, val state: PrivateReply)

    fun view(current: PrivateCompanionTab, line: Boolean): Snapshot? {
        if (closed || current != tab) return null
        val target = endpoint ?: return null
        val operation = if (line) PrivateCompanionWire.LIVE_VIEW else PrivateCompanionWire.SNAPSHOT
        return PrivateCompanionWire.exchange(target, PrivateCompanionWire.TAB, operation,
            { PrivateCompanionWire.writeTab(it, current) }, { reply ->
                val size = reply.readInt()
                if (size !in 0..PrivateCompanionLease.MAX_EVENTS) return@exchange null
                val events = List(size) { PrivateCompanionWire.readEvent(reply) }.filterNotNull()
                if (events.size != size || events.any { !it.transient }) return@exchange null
                val state = if (line) PrivateReply.from(reply.readString(), reply.readInt() == 1) else PrivateReply.external
                if (line && reply.dataAvail() != 0) return@exchange null
                Snapshot(events, state)
            })
    }

    private fun lost() {
        if (closed) return
        close()
        onLost()
    }

    override fun close() {
        if (closed) return
        closed = true
        val waiting = preparing
        preparing = null
        if (waiting != null) PrivateCompanionWire.exchange(waiting, PrivateCompanionWire.SERVICE,
            PrivateCompanionWire.CANCEL, { it.writeStrongBinder(token) }, { Unit })
        val previous = endpoint
        endpoint = null
        canStartTask = false
        if (previous != null) PrivateCompanionWire.exchange(previous, PrivateCompanionWire.TAB,
            PrivateCompanionWire.CLOSE, { PrivateCompanionWire.writeTab(it, tab) }, { Unit })
        if (bound) {
            bound = false
            runCatching { app.unbindService(connection) }
        }
    }
}
