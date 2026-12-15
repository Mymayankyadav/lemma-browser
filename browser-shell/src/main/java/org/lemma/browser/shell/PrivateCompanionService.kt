// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException

/** Main-process, bound-only service. No store, notification, logging or Personal Companion path. */
class PrivateCompanionService : Service() {
    private val sessions = mutableMapOf<String, Endpoint>()

    private val root = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PrivateCompanionWire.OPEN) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
            return try {
                data.enforceInterface(PrivateCompanionWire.SERVICE)
                val tab = PrivateCompanionWire.readTab(data) ?: return false
                val client = data.readStrongBinder() ?: return false
                if (data.dataAvail() != 0) return false
                val endpoint = open(tab, client, Binder.getCallingPid())
                reply.writeNoException()
                reply.writeStrongBinder(endpoint)
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = root

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return false
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun open(tab: PrivateCompanionTab, client: IBinder, pid: Int): Endpoint? = synchronized(sessions) {
        val previous = sessions[tab.ref]
        if (previous != null && previous.lease.tab.version > tab.version) return null
        val endpoint = Endpoint(PrivateCompanionLease(Process.myUid(), tab), client, pid)
        try {
            client.linkToDeath(endpoint.death, 0)
        } catch (_: RemoteException) {
            endpoint.lease.revoke()
            return null
        }
        if (!client.isBinderAlive) {
            endpoint.revoke()
            return null
        }
        previous?.revoke()
        sessions[tab.ref] = endpoint
        endpoint
    }

    private fun retire(endpoint: Endpoint) = synchronized(sessions) {
        if (sessions[endpoint.lease.tab.ref] === endpoint) sessions.remove(endpoint.lease.tab.ref)
        endpoint.revoke()
    }

    private fun clear() = synchronized(sessions) {
        val active = sessions.values.toList()
        sessions.clear()
        active.forEach { it.revoke() }
    }

    private inner class Endpoint(
        val lease: PrivateCompanionLease,
        private val client: IBinder,
        private val pid: Int,
    ) : Binder() {
        val death = IBinder.DeathRecipient { retire(this) }

        fun revoke() {
            lease.revoke()
            try {
                client.unlinkToDeath(death, 0)
            } catch (_: NoSuchElementException) {
                // Already unlinked by client death or a previous close.
            }
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in PrivateCompanionWire.SEND..PrivateCompanionWire.SNAPSHOT) {
                return super.onTransact(code, data, reply, flags)
            }
            val uid = Binder.getCallingUid()
            if (reply == null || uid != Process.myUid() || Binder.getCallingPid() != pid) return false
            return try {
                data.enforceInterface(PrivateCompanionWire.TAB)
                val tab = PrivateCompanionWire.readTab(data) ?: return false
                synchronized(sessions) {
                    if (sessions[tab.ref] !== this || !lease.accepts(uid, tab)) return false
                    when (code) {
                        PrivateCompanionWire.SEND -> {
                            val event = PrivateCompanionWire.readEvent(data) ?: return false
                            if (data.dataAvail() != 0) return false
                            val accepted = lease.append(uid, tab, event)
                            reply.writeNoException()
                            reply.writeInt(if (accepted) 1 else 0)
                        }
                        PrivateCompanionWire.CLOSE -> {
                            if (data.dataAvail() != 0) return false
                            retire(this)
                            reply.writeNoException()
                        }
                        PrivateCompanionWire.SNAPSHOT -> {
                            if (data.dataAvail() != 0) return false
                            val events = lease.snapshot(uid, tab) ?: return false
                            reply.writeNoException()
                            reply.writeInt(events.size)
                            events.forEach { PrivateCompanionWire.writeEvent(reply, it) }
                        }
                    }
                    true
                }
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
