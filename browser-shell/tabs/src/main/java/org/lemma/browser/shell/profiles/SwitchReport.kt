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
private const val RECEIPT = "org.lemma.browser.shell.ProfileSwitchReceipt"

/** Each endpoint accepts just one reply. Binder threads queue work and never wait for a UI thread. */
private class Receipt(
    private val peer: IBinder,
    private val main: Handler,
    private val watchThroughUi: Boolean = false,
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
        if (!watchThroughUi) unwatch()
        val posted = main.post {
            try {
                val live = !watchThroughUi || peerIsAlive()
                finish(accepted && live, confirmation.takeIf { live })
            } finally {
                if (watchThroughUi) unwatch()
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

private fun IBinder.send(descriptor: String, code: Int, accepted: Boolean, replyTo: IBinder?): Boolean {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    return try {
        data.writeInterfaceToken(descriptor)
        data.writeInt(if (accepted) 1 else 0)
        data.writeStrongBinder(replyTo)
        if (!transact(code, data, reply, 0)) return false
        reply.readException()
        true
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
            val ack = settle?.let { Receipt(receiver, main) { published, _ -> it(published) } }
            if (ack?.watch() == false || !receiver.send(RECEIPT, IBinder.FIRST_CALL_TRANSACTION, ack != null, ack)) {
                ack?.deliver(false, null)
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
            // This is only a source vote. Its unlabelled reservation must still observe
            // source death until the receiving UI commits. The source's final receipt
            // above deliberately consumes publication before its own queued cleanup.
            Receipt(endpoint, Handler(Looper.getMainLooper()), watchThroughUi = true) { accepted, confirmation ->
                if (!accepted || confirmation == null) vote(null)
                else vote { published ->
                    confirmation.send(RECEIPT, IBinder.FIRST_CALL_TRANSACTION, published, null)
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
