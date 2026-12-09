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
import java.net.URI
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.lemma.browser.lookups.MAX_RECIPE_RESULT_CHARS
import org.lemma.browser.lookups.isRecipeDocumentUrl
import org.lemma.browser.rules.Decision
import org.mozilla.geckoview.GeckoResult

/** One-shot client for the host package's non-exported, isolated reader service. */
internal class GuardedDocuments(context: Context, audit: AuditDestination) {
    private val app = context.applicationContext
    private val auditEndpoint = audit.endpoint(app)

    fun read(
        profileId: String, document: String, extraction: JSONObject,
        redirectRoute: String? = null, omitCookies: Boolean = false,
        allowRedirect: (String) -> Boolean = { false },
    ): CompletableFuture<JSONObject> = Request(
        app, auditEndpoint, profileId, document, extraction.toString(), redirectRoute, omitCookies, allowRedirect,
    ).start()

    private class Request(
        private val app: Context,
        private val auditEndpoint: Bundle,
        private val profile: String,
        private val document: String,
        private val extraction: String,
        private val redirectRoute: String?,
        private val omitCookies: Boolean,
        private val allowRedirect: (String) -> Boolean,
    ) : ServiceConnection {
        private val result = CompletableFuture<JSONObject>()
        private val handler = Handler(Looper.getMainLooper(), ::receive)
        private val endpoint = Messenger(handler)
        private val timeout = Runnable { fail() }
        private var registered = false
        private var service: Messenger? = null
        private var receiving = false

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
                        putBoolean("omitCookies", omitCookies)
                        putBundle("audit", auditEndpoint)
                        if (redirectRoute != null) {
                            putString("redirectRoute", redirectRoute)
                            putBinder("redirectRule", GuardChannel { code, request ->
                                val target = request.getString("document")
                                if (code != GuardChannel.EVALUATE || target == null) null else Bundle().apply {
                                    putBoolean("allow", !result.isDone && allowRedirect(target) && !result.isDone)
                                }
                            })
                        }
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

/** A single GET redirect with a host-declared origin/path and a live owner rule at release. */
internal class DocumentRedirect(val route: String, private val rule: IBinder) {
    init {
        require(isRecipeDocumentUrl(route) && '?' !in route && URI(route).rawPath.isNotEmpty())
    }

    private var attempted = false
    private var authorized: Pair<String, String>? = null
    var releasedDocument: String? = null
        private set

    fun matches(document: String) = isRecipeDocumentUrl(document) && document.substringBefore('?') == route

    fun evaluate(id: String, document: String): GeckoResult<Decision> {
        if (attempted || !matches(document)) return GeckoResult.fromValue(Decision.BLOCKED)
        attempted = true
        val request = Bundle().apply { putString("document", document) }
        return GuardChannel.call(rule, GuardChannel.EVALUATE, request).map { reply ->
            if (reply?.getBoolean("allow") == true) {
                authorized = id to document
                Decision.ALLOW
            } else Decision.BLOCKED
        }
    }

    /** Called only after the durable pre-release audit for this exact admission. */
    fun release(id: String): Boolean {
        val (_, document) = authorized?.takeIf { it.first == id } ?: return false
        authorized = null
        releasedDocument = document
        return true
    }
}

internal object DocumentProtocol {
    const val ACTION = "org.lemma.browser.guard.READ_DOCUMENT"
    const val READ = 1
    const val CANCEL = 2
    const val RESULT = 3
    const val FAILED = 4
}

/** Transfer only a handle in the initial Messenger reply. The caller pulls bounded Binder pages. */
internal fun documentResult(text: String): Bundle {
    require(text.length in 1..MAX_RECIPE_RESULT_CHARS)
    return Bundle().apply {
        putInt("length", text.length)
        putBinder("result", GuardChannel { code, data ->
            if (code == GuardChannel.TEXT_PAGE) text.textPage(data) else null
        })
    }
}

internal fun readDocumentResult(result: Bundle): GeckoResult<JSONObject> {
    val length = result.getInt("length")
    require(length in 1..MAX_RECIPE_RESULT_CHARS)
    return GuardChannel.readDocumentResult(checkNotNull(result.getBinder("result")), length)
}
