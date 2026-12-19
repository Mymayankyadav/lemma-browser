// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import org.lemma.browser.shell.profiles.HoldSource
import org.lemma.browser.shell.profiles.REPORT_SWITCH
import org.lemma.browser.shell.profiles.SwitchDestination
import org.lemma.browser.shell.profiles.SwitchSource
import org.lemma.browser.shell.profiles.TabTransferOrigin
import org.lemma.browser.shell.profiles.readTabOrigin
import org.lemma.browser.shell.profiles.receiveReport
import org.lemma.browser.shell.profiles.switchDestination
import org.lemma.browser.shell.profiles.writeTabOrigin

/** The launch contains a one-use Binder capability. Only that in-memory channel carries addresses. */
internal class PrivateTabTransfer(
    addresses: List<String>,
    onMoved: ((Set<Int>) -> Unit)?,
    private val origin: TabTransferOrigin? = null,
) : Binder() {
    private val main = Handler(Looper.getMainLooper())
    private val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
    private val timeout = Runnable { finish(emptySet()) }
    private var pending: List<String>? = addresses.toList()
    private val size = addresses.size
    private var callback = onMoved
    private var claimed = false
    private var source: SwitchSource? = null

    init {
        main.postDelayed(timeout, TIMEOUT_MS)
    }

    fun bindSwitch(retire: HoldSource) {
        check(source == null && origin?.switching == true && callback == null)
        source = SwitchSource(deadline, retire)
    }

    @Synchronized
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != READ && code != REPORT && code != REPORT_SWITCH) return super.onTransact(code, data, reply, flags)
        if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
        data.enforceInterface(DESCRIPTOR)
        if (SystemClock.elapsedRealtime() >= deadline) finish(emptySet())

        if (code == READ) {
            if (data.dataAvail() != 0) return false
            val addresses = pending
            if (addresses != null) claimed = true
            pending = null
            reply.writeNoException()
            reply.writeStringList(addresses.orEmpty())
            reply.writeTabOrigin(if (addresses != null) origin else null)
            reply.writeLong(deadline)
            if (callback == null && source == null) finish(emptySet())
        } else if (code == REPORT_SWITCH) {
            if (!claimed || source?.receiveReport(data, reply, main) != true) return false
            claimed = false
            main.removeCallbacks(timeout)
        } else {
            val accepted = data.createIntArray() ?: return false
            if (data.dataAvail() != 0 || accepted.size > size || accepted.any { it !in 0 until size }) return false
            if (!claimed && accepted.isNotEmpty()) return false
            finish(accepted.toSet())
            reply.writeNoException()
        }
        return true
    }

    @Synchronized
    fun finish(accepted: Set<Int>) {
        pending = null
        claimed = false
        source?.let { main.post { it.decide(false, SystemClock.elapsedRealtime()) } }
        val listener = callback
        callback = null
        main.removeCallbacks(timeout)
        if (listener != null) main.post { listener(accepted) }
    }

    data class Opening(
        val urls: List<String>, val origin: TabTransferOrigin?, val destination: SwitchDestination?,
    )

    companion object {
        const val EXTRA = "org.lemma.browser.shell.privateTabTransfer"
        private const val DESCRIPTOR = "org.lemma.browser.shell.PrivateTabTransfer"
        private const val READ = IBinder.FIRST_CALL_TRANSACTION
        private const val REPORT = READ + 1
        private const val TIMEOUT_MS = 120_000L

        fun receive(endpoint: IBinder): List<String> = receiveWithOrigin(endpoint).first

        fun receiveWithOrigin(endpoint: IBinder): Pair<List<String>, TabTransferOrigin?> =
            receiveOpening(endpoint).let { it.urls to it.origin }

        fun receiveOpening(endpoint: IBinder): Opening =
            exchange(endpoint, READ) { reply ->
                val urls = reply.createStringArrayList().orEmpty()
                val origin = reply.readTabOrigin()
                val deadline = reply.readLong()
                check(reply.dataAvail() == 0)
                Opening(urls, origin, if (origin?.switching == true) switchDestination(endpoint, DESCRIPTOR, deadline) else null)
            } ?: Opening(emptyList(), null, null)

        fun report(endpoint: IBinder, accepted: Set<Int>) {
            exchange(endpoint, REPORT, write = { it.writeIntArray(accepted.toIntArray()) }) { Unit }
        }

        private fun <T> exchange(
            endpoint: IBinder,
            code: Int,
            write: (Parcel) -> Unit = {},
            read: (Parcel) -> T,
        ): T? {
            val request = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                request.writeInterfaceToken(DESCRIPTOR)
                write(request)
                if (!endpoint.transact(code, request, reply, 0)) return null
                reply.readException()
                read(reply)
            } catch (_: RemoteException) {
                null
            } catch (_: RuntimeException) {
                null
            } finally {
                reply.recycle()
                request.recycle()
            }
        }
    }
}
