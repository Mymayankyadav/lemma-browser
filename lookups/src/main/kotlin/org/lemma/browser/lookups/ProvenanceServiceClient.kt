// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.endpoint
import org.lemma.browser.guard.readDocumentResult

internal object ProvenanceProtocol {
    const val SERVICE = "org.lemma.browser.core.ProvenanceService"
    const val ACTION = "org.lemma.browser.PROVENANCE"
    const val START = 1
    const val CANCEL = 2
    const val RESULT = 3
}

/** The foreground process can submit only one of the dedicated service's fixed-purpose operations. */
internal class ProvenanceServiceClient(context: Context, audit: AuditDestination) {
    private val app = context.applicationContext
    private val auditEndpoint = audit.endpoint(app)
    private val main = Handler(Looper.getMainLooper())

    fun execute(kind: String, input: Bundle): CompletableFuture<JSONObject> {
        val result = CompletableFuture<JSONObject>()
        fun fail() { result.completeExceptionally(IllegalStateException("Provenance service unavailable")) }
        val deadline = Runnable(::fail)
        val reply = Messenger(Handler(main.looper) { msg ->
            if (msg.sendingUid == Process.myUid() && !result.isDone) {
                if (msg.what == ProvenanceProtocol.RESULT) {
                    runCatching {
                        readDocumentResult(msg.data).accept({ value ->
                            if (value != null) result.complete(value) else fail()
                        }, { fail() })
                    }.onFailure { fail() }
                } else fail()
            }
            true
        })
        val connection = object : ServiceConnection {
            var bound = false
            var service: Messenger? = null
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (result.isDone) return
                service = Messenger(binder)
                runCatching { service?.send(Message.obtain(null, ProvenanceProtocol.START).apply {
                    replyTo = reply
                    data = Bundle(input).apply { putString("kind", kind); putBundle("audit", auditEndpoint) }
                }) }.onFailure { fail() }
            }
            override fun onServiceDisconnected(name: ComponentName) = fail()
            override fun onBindingDied(name: ComponentName) = fail()
            override fun onNullBinding(name: ComponentName) = fail()
            fun release() {
                main.removeCallbacks(deadline)
                runCatching { service?.send(Message.obtain(null, ProvenanceProtocol.CANCEL).apply { replyTo = reply }) }
                if (bound) app.unbindService(this)
            }
        }
        result.whenComplete { _, _ -> main.post { connection.release() } }
        main.post {
            if (!result.isDone) {
                val intent = Intent(ProvenanceProtocol.ACTION).setClassName(app, ProvenanceProtocol.SERVICE)
                connection.bound = runCatching { app.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
                    .getOrDefault(false)
                if (connection.bound) main.postDelayed(deadline, 30_000L) else fail()
            }
        }
        return result
    }
}
