// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.atomic.AtomicReference

/** Identity only. Android resolves this component in :lemma_private, never from an OPEN parcel. */
class PrivateCompanionVisibilityService : Service() {
    private val verifier = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PrivateCompanionWire.CONSUME) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid() ||
                Binder.getCallingPid() == Process.myPid()) return false
            return try {
                data.enforceInterface(PrivateCompanionWire.VISIBILITY)
                val pid = data.readInt()
                val tab = PrivateCompanionWire.readTab(data) ?: return false
                val client = data.readStrongBinder() ?: return false
                if (data.dataAvail() != 0) return false
                val current = pid == Process.myPid() && PrivateCompanionBridge.consume(pid, tab, client)
                reply.writeNoException()
                reply.writeInt(if (current) 1 else 0)
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = verifier
}

/**
 * There is no grant to renew. Only the foreground UI can start an attempt, and
 * the permit exists only during its synchronous OPEN transaction. The nested
 * Binder callback consumes the permit without reading Views or waiting for UI.
 */
internal class PrivateCompanionAdmission<T : Any> {
    private class Permit<T>(val pid: Int, val tab: PrivateCompanionTab, val token: T)
    private val pending = AtomicReference<Permit<T>?>()

    fun <Result> duringOpen(pid: Int, tab: PrivateCompanionTab, token: T, open: () -> Result?): Result? {
        if (pid <= 0 || !tab.valid()) return null
        val permit = Permit(pid, tab, token)
        if (!pending.compareAndSet(null, permit)) return null
        return try {
            open()
        } finally {
            pending.compareAndSet(permit, null)
        }
    }

    fun consume(pid: Int, tab: PrivateCompanionTab, token: T): Boolean {
        val expected = pending.get() ?: return false
        return pid == expected.pid && tab == expected.tab && token === expected.token &&
            pending.compareAndSet(expected, null)
    }
}
