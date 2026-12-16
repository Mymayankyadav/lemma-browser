// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock

internal const val REPORT_SWITCH = IBinder.FIRST_CALL_TRANSACTION + 2
private const val COMMIT = "org.lemma.browser.shell.ProfileSwitchCommit"
private const val RECEIPT = "org.lemma.browser.shell.ProfileSwitchReceipt"

/** Each endpoint accepts just one reply. Binder threads queue work and never wait for a UI thread. */
private class Receipt(
    private val peer: IBinder,
    private val main: Handler,
    result: (Boolean, IBinder?) -> Unit,
) : Binder(), IBinder.DeathRecipient {
    private val reply = SwitchReply(result)
    @Volatile private var peerDied = false

    fun watch(): Boolean = try {
        peer.linkToDeath(this, 0)
        true
    } catch (_: RemoteException) {
        false
    }

    override fun binderDied() {
        peerDied = true
        deliver(false, null)
    }

    private fun unwatch() { runCatching { peer.unlinkToDeath(this, 0) } }

    fun peerIsAlive(): Boolean = !peerDied && peer.isBinderAlive

    fun deliver(accepted: Boolean, confirmation: IBinder?): Boolean {
        val finish = reply.take() ?: return false
        val posted = main.post {
            try {
                val live = peerIsAlive()
                finish(accepted && live, confirmation.takeIf { live })
            } finally {
                unwatch()
            }
        }
        if (!posted) unwatch()
        return posted
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
        data.enforceInterface(RECEIPT)
        val accepted = data.readInt()
        val confirmation = data.readStrongBinder()
        if (accepted !in 0..1 || data.dataAvail() != 0 || !deliver(accepted == 1, confirmation)) return false
        reply.writeNoException()
        return true
    }
}

/** The only final decision. Binder replies synchronously without calling into either tray. */
private class Commit(
    private val receiver: IBinder,
    private val main: Handler,
    admission: SwitchAdmission,
    settle: SwitchSettlement,
) : Binder(), IBinder.DeathRecipient {
    private val owner = PendingAdmission(admission, settle, SystemClock::elapsedRealtime,
        post = { main.post(it) },
        cancel = { timeout ->
            main.removeCallbacks(timeout)
            runCatching { receiver.unlinkToDeath(this, 0) }
        })

    fun start(): Boolean {
        if (!owner.start { task, delay -> main.postDelayed(task, delay) }) return false
        return try {
            receiver.linkToDeath(this, 0)
            true
        } catch (_: RemoteException) {
            binderDied()
            false
        }
    }

    override fun binderDied() { owner.take(false) }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
        data.enforceInterface(COMMIT)
        val request = data.readInt()
        if (request !in 0..1 || data.readStrongBinder() != null || data.dataAvail() != 0) return false
        val yes = owner.take(request == 1 && receiver.isBinderAlive)
        reply.writeNoException()
        reply.writeInt(if (yes) 1 else 0)
        return true
    }
}

private fun IBinder.send(descriptor: String, code: Int, accepted: Boolean, replyTo: IBinder?): Boolean {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    return try {
        data.writeInterfaceToken(descriptor)
        data.writeInt(if (accepted) 1 else 0)
        data.writeStrongBinder(replyTo)
        if (!transact(code, data, reply, 0)) return false
        reply.readException()
        descriptor != COMMIT || (reply.readInt() == 1 && reply.dataAvail() == 0)
    } catch (_: RemoteException) {
        false
    } catch (_: RuntimeException) {
        false
    } finally {
        data.recycle()
        reply.recycle()
    }
}

/** The issuing Binder has already checked the UID, interface and one-use claim. */
internal fun SwitchSource.receiveReport(data: Parcel, reply: Parcel, main: Handler): Boolean {
    val ready = data.readInt()
    val receiver = data.readStrongBinder()
    if (ready != (if (receiver == null) 0 else 1) || data.dataAvail() != 0) return false
    if (!main.post {
        val settle = decide(receiver != null, SystemClock.elapsedRealtime())
        if (receiver != null) {
            val commit = settle?.let { Commit(receiver, main, admission, it) }?.takeIf { it.start() }
            if (!receiver.send(RECEIPT, IBinder.FIRST_CALL_TRANSACTION, commit != null, commit)) {
                commit?.binderDied()
            }
        }
    }) return false
    reply.writeNoException()
    return true
}

internal fun switchDestination(endpoint: IBinder, descriptor: String, deadline: Long): SwitchDestination {
    var voteReceipt: Receipt? = null
    return SwitchDestination(deadline, SystemClock::elapsedRealtime, report = { vote ->
        val receipt = vote?.let {
            // A vote leaves the reservation invisible. Keep watching until its UI turn ends.
            Receipt(endpoint, Handler(Looper.getMainLooper())) { accepted, confirmation ->
                if (!accepted || confirmation == null) vote(null)
                else vote { ready ->
                    confirmation.send(COMMIT, IBinder.FIRST_CALL_TRANSACTION, ready, null)
                }
            }
        }
        voteReceipt = receipt
        if (receipt?.watch() == false || !endpoint.send(descriptor, REPORT_SWITCH, receipt != null, receipt)) {
            receipt?.deliver(false, null)
            false
        } else true
    }, sourceAlive = { voteReceipt?.peerIsAlive() ?: endpoint.isBinderAlive })
}
