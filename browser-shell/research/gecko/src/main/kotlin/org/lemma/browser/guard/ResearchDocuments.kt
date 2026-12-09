// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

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
import android.os.RemoteException
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.lemma.browser.lookups.PublicResearchReadPermit

/** One-shot client for the host package's non-exported, isolated reader service. */
internal class ResearchDocuments(context: Context, audit: AuditDestination) {
    private val app = context.applicationContext
    private val auditEndpoint = audit.endpoint(app)

    fun read(document: String, readySelector: String?, waitMs: Int, permit: PublicResearchReadPermit): CompletableFuture<JSONObject> =
        Request(app, auditEndpoint, document, readySelector, waitMs, permit).start()

    private class Request(
        private val app: Context,
        private val auditEndpoint: Bundle,
        private val document: String,
        private val readySelector: String?,
        private val waitMs: Int,
        private val permit: PublicResearchReadPermit,
    ) : ServiceConnection {
        private val result = CompletableFuture<JSONObject>()
        private val handler = Handler(Looper.getMainLooper(), ::receive)
        private val endpoint = Messenger(handler)
        private val timeout = Runnable { fail() }
        private var registered = false
        private var service: Messenger? = null
        private var receiving = false
        private val authorization = GuardChannel { code, payload ->
            if (code != GuardChannel.EVALUATE || payload.keySet() != setOf("document")) null else {
                Bundle().apply { putBoolean("allowed", permit.allows(payload.getString("document").orEmpty())) }
            }
        }

        fun start(): CompletableFuture<JSONObject> {
            result.whenComplete { _, _ ->
                permit.close()
                handler.post(::release)
            }
            handler.post {
                if (!result.isDone) bind()
            }
            return result
        }

        private fun bind() {
            if (!permit.allows(document)) { fail(); return }
            registered = true
            val bound = try {
                app.bindService(Intent(app, ResearchDocumentService::class.java).setAction(DocumentProtocol.ACTION),
                    this, Context.BIND_AUTO_CREATE)
            } catch (_: SecurityException) {
                false
            }
            if (bound) handler.postDelayed(timeout, 30_000L) else fail()
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (result.isDone) return
            if (!permit.allows(document)) { fail(); return }
            service = Messenger(binder)
            try {
                service?.send(Message.obtain(null, DocumentProtocol.READ).apply {
                    replyTo = endpoint
                    data = Bundle().apply {
                        putString("document", document)
                        putString("readySelector", readySelector)
                        putInt("waitMs", waitMs)
                        putBundle("audit", auditEndpoint)
                        putBinder("authorization", authorization)
                    }
                })
            } catch (_: RemoteException) {
                fail()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = fail()
        override fun onBindingDied(name: ComponentName) = fail()
        override fun onNullBinding(name: ComponentName) = fail()

        private fun receive(message: Message): Boolean {
            if (result.isDone || message.sendingUid != Process.myUid()) return true
            try {
                when (message.what) {
                    DocumentProtocol.RESULT -> if (!receiving) {
                        receiving = true
                        readDocumentResult(message.data).accept({
                            result.complete(checkNotNull(it))
                        }, { fail() })
                    }
                    DocumentProtocol.FAILED -> fail()
                }
            } catch (_: Exception) {
                fail()
            }
            return true
        }

        private fun fail() {
            result.completeExceptionally(IllegalStateException("Research document unavailable"))
        }

        private fun release() {
            handler.removeCallbacks(timeout)
            val current = service
            service = null
            try {
                current?.send(Message.obtain(null, DocumentProtocol.CANCEL).apply { replyTo = endpoint })
            } catch (_: RemoteException) {
                // A dead service has already released the document.
            }
            if (registered) {
                registered = false
                try {
                    app.unbindService(this)
                } catch (_: IllegalArgumentException) {
                    // Android did not retain the rejected binding.
                }
            }
        }
    }
}
