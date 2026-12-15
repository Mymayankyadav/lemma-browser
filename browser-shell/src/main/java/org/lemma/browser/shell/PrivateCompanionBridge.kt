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

internal data class PrivateCompanionTab(val ref: String, val version: Int) {
    fun valid() = ref.isNotBlank() && ref.length <= 128 && version > 0
}

internal enum class PrivateCompanionEventKind { MESSAGE, ASK_PAGE, SELECTION }

/** No generated toString containing the owner's text. Never serialize outside the live Binder. */
internal class PrivateCompanionEvent(
    val kind: PrivateCompanionEventKind,
    val text: String,
    val transient: Boolean,
)

/** The per-binding gate, also used by the JVM tests. A revoked lease cannot be reopened. */
internal class PrivateCompanionLease(private val uid: Int, val tab: PrivateCompanionTab) {
    private var open = tab.valid()
    private val events = mutableListOf<PrivateCompanionEvent>()

    @Synchronized
    fun accepts(callerUid: Int, current: PrivateCompanionTab): Boolean =
        open && uid == callerUid && tab == current

    @Synchronized
    fun append(callerUid: Int, current: PrivateCompanionTab, event: PrivateCompanionEvent): Boolean {
        if (!accepts(callerUid, current) || !event.transient ||
            event.text.isBlank() || event.text.length > MAX_TEXT || events.size >= MAX_EVENTS) return false
        events.add(event)
        return true
    }

    @Synchronized
    fun snapshot(callerUid: Int, current: PrivateCompanionTab): List<PrivateCompanionEvent>? =
        if (accepts(callerUid, current)) events.toList() else null

    @Synchronized
    fun revoke() {
        open = false
        events.clear()
    }

    companion object {
        const val MAX_TEXT = 8192
        const val MAX_EVENTS = 32
    }
}

internal object PrivateCompanionWire {
    const val SERVICE = "org.lemma.browser.shell.PrivateCompanionService"
    const val TAB = "org.lemma.browser.shell.PrivateCompanionTab"
    const val OPEN = IBinder.FIRST_CALL_TRANSACTION
    const val SEND = IBinder.FIRST_CALL_TRANSACTION
    const val CLOSE = SEND + 1
    const val SNAPSHOT = SEND + 2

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
    }

    fun readEvent(parcel: Parcel): PrivateCompanionEvent? {
        val kind = PrivateCompanionEventKind.entries.getOrNull(parcel.readInt()) ?: return null
        val transient = parcel.readInt() == 1
        val text = parcel.readString() ?: return null
        return PrivateCompanionEvent(kind, text, transient)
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
) : AutoCloseable {
    private val app = context.applicationContext
    private val token = Binder()
    private var endpoint: IBinder? = null
    private var bound = false
    private var closed = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (closed || !bound) return
            endpoint = PrivateCompanionWire.exchange(service, PrivateCompanionWire.SERVICE,
                PrivateCompanionWire.OPEN, { request ->
                    PrivateCompanionWire.writeTab(request, tab)
                    request.writeStrongBinder(token)
                }, { it.readStrongBinder() })
            if (endpoint == null) lost()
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

    fun send(current: PrivateCompanionTab, kind: PrivateCompanionEventKind, text: String): Boolean {
        if (closed || current != tab || text.isBlank() || text.length > PrivateCompanionLease.MAX_TEXT) return false
        val target = endpoint ?: return false
        return PrivateCompanionWire.exchange(target, PrivateCompanionWire.TAB, PrivateCompanionWire.SEND,
            { request ->
                PrivateCompanionWire.writeTab(request, current)
                PrivateCompanionWire.writeEvent(request, PrivateCompanionEvent(kind, text, transient = true))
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
        if (previous != null) PrivateCompanionWire.exchange(previous, PrivateCompanionWire.TAB,
            PrivateCompanionWire.CLOSE, { PrivateCompanionWire.writeTab(it, tab) }, { Unit })
        if (bound) {
            bound = false
            app.unbindService(connection)
        }
    }
}
