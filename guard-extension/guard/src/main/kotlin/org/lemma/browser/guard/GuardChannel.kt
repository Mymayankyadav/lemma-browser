// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult

internal fun interface GuardAudit {
    fun record(decision: NetworkDecision): GeckoResult<Unit>
}

/** Same-app callbacks. The guarded process never makes a blocking IPC call on its UI thread. */
internal class GuardChannel(private val receive: (Int, Bundle) -> Bundle?) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in RECORD..CONFIGURATION) return super.onTransact(code, data, reply, flags)
        if (reply == null || getCallingUid() != Process.myUid()) return false
        data.enforceInterface(DESCRIPTOR)
        val payload = data.readBundle(javaClass.classLoader) ?: return false
        if (data.dataAvail() != 0) return false
        val result = receive(code, payload) ?: return false
        reply.writeNoException()
        reply.writeBundle(result)
        return true
    }

    companion object {
        const val RECORD = IBinder.FIRST_CALL_TRANSACTION
        const val CLAIM = RECORD + 1
        const val EVALUATE = CLAIM + 1
        const val CONFIGURATION = EVALUATE + 1
        private const val DESCRIPTOR = "org.lemma.browser.guard.callback"
        private val workers = ThreadPoolExecutor(
            4, 4, 15, TimeUnit.SECONDS, ArrayBlockingQueue(128),
            { work -> Thread(work, "Lemma guard callback").apply { isDaemon = true } },
        ).apply { allowCoreThreadTimeOut(true) }

        fun call(endpoint: IBinder, code: Int, payload: Bundle): GeckoResult<Bundle> =
            defer { exchange(endpoint, code, payload) }

        // Valid route sets can be larger than a single Android Binder transaction.
        fun claimDrive(endpoint: IBinder, stop: IBinder): GeckoResult<JSONObject> = defer {
            val claim = exchange(endpoint, CLAIM, Bundle().apply { putBinder("stop", stop) })
            val length = claim.getInt("length")
            check(length > 0) { "Empty Drive configuration" }
            val configuration = StringBuilder()
            while (configuration.length < length) {
                val offset = configuration.length
                val page = exchange(endpoint, CONFIGURATION, Bundle().apply { putInt("offset", offset) })
                val chunk = page.getString("chunk").orEmpty()
                check(chunk.length in 1..minOf(DriveLaunch.CHUNK_CHARS, length - offset)) {
                    "Incomplete Drive configuration"
                }
                configuration.append(chunk)
            }
            JSONObject(configuration.toString())
        }

        private fun <T> defer(request: () -> T): GeckoResult<T> {
            val result = GeckoResult<T>()
            try {
                workers.execute {
                    try {
                        result.complete(request())
                    } catch (error: Exception) {
                        result.completeExceptionally(error)
                    }
                }
            } catch (error: RuntimeException) {
                result.completeExceptionally(error)
            }
            return result
        }

        private fun exchange(endpoint: IBinder, code: Int, payload: Bundle): Bundle {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeBundle(payload)
                check(endpoint.transact(code, data, reply, 0)) { "Guard callback unavailable" }
                reply.readException()
                checkNotNull(reply.readBundle(GuardChannel::class.java.classLoader))
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}

/** Retained by the remote guard while it has decisions to report, independent of page delivery. */
internal fun NetworkAudit.endpoint(): IBinder {
    val main = Handler(Looper.getMainLooper())
    return GuardChannel { code, payload ->
        if (code != GuardChannel.RECORD) null else {
            val task = FutureTask { record(payload.decision()) }
            if (Looper.myLooper() == main.looper) task.run() else main.post(task)
            try {
                task.get(5, TimeUnit.SECONDS)
            } catch (error: Exception) {
                task.cancel(false)
                throw IllegalStateException("Guard audit was not recorded", error)
            }
            Bundle.EMPTY
        }
    }
}

internal fun IBinder.remoteAudit() = GuardAudit { decision ->
    GuardChannel.call(this, GuardChannel.RECORD, decision.bundle()).map { Unit }
}

internal fun NetworkDecision.bundle() = Bundle().apply {
    putString("epoch", epoch)
    putString("requestId", requestId)
    putString("method", method)
    putString("source", source)
    putString("initiator", initiator)
    putString("destination", destination)
    putBoolean("allowed", allowed)
    putString("reason", reason)
    putLong("elapsedMs", elapsedMs)
}

private fun Bundle.decision() = NetworkDecision(
    getString("epoch").orEmpty(), getString("requestId").orEmpty(), getString("method"),
    getString("source").orEmpty(), getString("initiator"), getString("destination"),
    getBoolean("allowed"), getString("reason").orEmpty(), getLong("elapsedMs"),
)
