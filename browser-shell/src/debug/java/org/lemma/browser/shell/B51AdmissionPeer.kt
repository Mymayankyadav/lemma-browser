// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Debug sample only. A second real client in the actual Private process.
 * It can bind the same service and supply a token, but does not own the UI. */
class B51AdmissionPeer : Service() {
    private val connected = CountDownLatch(1)
    @Volatile private var root: IBinder? = null
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            root = service
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName) { root = null }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (!bound) bound = bindService(Intent(this, PrivateCompanionService::class.java), connection, Context.BIND_AUTO_CREATE)
        return peer.takeIf { bound }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }

    private val peer = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != CHECK) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid() ||
                Binder.getCallingPid() == Process.myPid()) return false
            data.enforceInterface(DESCRIPTOR)
            val tab = PrivateCompanionWire.readTab(data) ?: return false
            val issued = data.readStrongBinder() ?: return false
            if (data.dataAvail() != 0 || !connected.await(15, TimeUnit.SECONDS)) return false
            val service = root ?: return false
            val ready = CountDownLatch(1)
            val token = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code != PrivateCompanionWire.READY || Binder.getCallingUid() != Process.myUid()) return false
                    data.enforceInterface(PrivateCompanionWire.CLIENT)
                    ready.countDown()
                    return true
                }
            }
            // A broken transport is a test failure. Require a successful Binder
            // reply with an explicit denial and no task capability each time.
            fun refused(candidate: IBinder) = PrivateCompanionWire.exchange(service, PrivateCompanionWire.SERVICE,
                PrivateCompanionWire.OPEN, {
                    PrivateCompanionWire.writeTab(it, tab)
                    it.writeStrongBinder(candidate)
                }, {
                    it.dataAvail() > Int.SIZE_BYTES && it.readStrongBinder() == null &&
                        it.dataAvail() == Int.SIZE_BYTES && it.readInt() == 0 && it.dataAvail() == 0
                }) == true

            val issuedReplay = refused(issued)
            val direct = refused(token)
            val prepared = PrivateCompanionWire.exchange(service, PrivateCompanionWire.SERVICE,
                PrivateCompanionWire.PREPARE, { it.writeStrongBinder(token) }, { it.readInt() == 1 }) == true &&
                ready.await(15, TimeUnit.SECONDS)
            val afterReady = prepared && refused(token)
            val replay = refused(token)
            reply.writeNoException()
            reply.writeInt(Process.myUid())
            reply.writeInt(Process.myPid())
            for (result in listOf(issuedReplay, direct, prepared, afterReady, replay)) reply.writeInt(if (result) 1 else 0)
            return true
        }
    }

    companion object {
        const val CHECK = IBinder.FIRST_CALL_TRANSACTION
        const val DESCRIPTOR = "org.lemma.browser.shell.B51AdmissionPeer"
    }
}
