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

/** One-shot client for the host package's non-exported, isolated reader service. */
internal class GuardedDocuments(context: Context, audit: AuditDestination) {
    private val app = context.applicationContext
    private val auditEndpoint = audit.endpoint(app)

    fun read(profileId: String, document: String, extraction: JSONObject): CompletableFuture<JSONObject> =
        Request(app, auditEndpoint, profileId, document, extraction.toString()).start()

    private class Request(
        private val app: Context,
        private val auditEndpoint: Bundle,
        private val profile: String,
        private val document: String,
        private val extraction: String,
    ) : ServiceConnection {
        private val result = CompletableFuture<JSONObject>()
        private val handler = Handler(Looper.getMainLooper(), ::receive)
        private val endpoint = Messenger(handler)
        private val timeout = Runnable { fail() }
        private var registered = false
        private var service: Messenger? = null

        fun start(): CompletableFuture<JSONObject> {
            result.whenComplete { _, _ -> handler.post(::release) }
            handler.post {
                if (!result.isDone) bind()
            }
            return result
        }

        private fun bind() {
            registered = true
            val bound = try {
                app.bindService(Intent(app, GuardedDocumentService::class.java).setAction(DocumentProtocol.ACTION),
                    this, Context.BIND_AUTO_CREATE)
            } catch (_: SecurityException) {
                false
            }
            if (bound) handler.postDelayed(timeout, 30_000L) else fail()
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (result.isDone) return
            service = Messenger(binder)
            try {
                service?.send(Message.obtain(null, DocumentProtocol.READ).apply {
                    replyTo = endpoint
                    data = Bundle().apply {
                        putString("profile", profile)
                        putString("document", document)
                        putString("extraction", extraction)
                        putBundle("audit", auditEndpoint)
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
                    DocumentProtocol.RESULT -> result.complete(JSONObject(message.data.getString("result").orEmpty()))
                    DocumentProtocol.FAILED -> fail()
                }
            } catch (_: Exception) {
                fail()
            }
            return true
        }

        private fun fail() {
            result.completeExceptionally(IllegalStateException("Lookup document unavailable"))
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

internal object DocumentProtocol {
    const val ACTION = "org.lemma.browser.guard.READ_DOCUMENT"
    const val READ = 1
    const val CANCEL = 2
    const val RESULT = 3
    const val FAILED = 4
}
