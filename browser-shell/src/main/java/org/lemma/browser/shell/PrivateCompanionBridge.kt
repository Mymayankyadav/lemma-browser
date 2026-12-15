// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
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
    const val OPEN = IBinder.FIRST_CALL_TRANSACTION
    const val SEND = IBinder.FIRST_CALL_TRANSACTION
    const val CLOSE = SEND + 1
    const val SNAPSHOT = SEND + 2
    const val AUTHORIZE = SEND + 3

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
    private val token = Binder()
    private var endpoint: IBinder? = null
    private var bound = false
    private var closed = false
    val ready: Boolean get() = !closed && endpoint != null
    var canStartTask = false
        private set

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (closed || !bound) return
            endpoint = PrivateCompanionWire.exchange(service, PrivateCompanionWire.SERVICE,
                PrivateCompanionWire.OPEN, { request ->
                    PrivateCompanionWire.writeTab(request, tab)
                    request.writeStrongBinder(token)
                }, { reply ->
                    reply.readStrongBinder().also { canStartTask = reply.readInt() == 1 }
                })
            if (endpoint == null) lost() else onReady()
        }

        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) = lost()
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

    fun snapshot(current: PrivateCompanionTab): List<PrivateCompanionEvent>? {
        if (closed || current != tab) return null
        val target = endpoint ?: return null
        return PrivateCompanionWire.exchange(target, PrivateCompanionWire.TAB, PrivateCompanionWire.SNAPSHOT,
            { PrivateCompanionWire.writeTab(it, current) }, { reply ->
                val size = reply.readInt()
                if (size !in 0..PrivateCompanionLease.MAX_EVENTS) null
                else List(size) { PrivateCompanionWire.readEvent(reply) }.filterNotNull()
                    .takeIf { it.size == size && it.all(PrivateCompanionEvent::transient) }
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
