// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.lemma.browser.agent.media.webMediaAddress
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.WebExtension
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.URI

private const val EXTENSION_ID = "owner-menu@lemma.invalid"
private const val NATIVE_APP = "lemma.media_save"

internal fun mediaMenuExtension(session: GeckoSession): GeckoResult<WebExtension> = try {
    // B30 keeps this Gecko 145 method for access to the runtime that owns the session.
    val runtime = GeckoSession::class.java.getDeclaredMethod("getRuntime").apply { isAccessible = true }
        .invoke(session) as GeckoRuntime
    runtime.webExtensionController.ensureBuiltIn("resource://android/res/raw/", EXTENSION_ID)
} catch (failure: Exception) {
    GeckoResult.fromException(failure)
}

/** The owner-media channel has independent requests and cannot dispatch B30 commands. */
internal class MediaDocumentConnection(
    val session: GeckoSession,
    private val extension: WebExtension,
    private val navigationStarted: () -> Unit,
    private val changed: () -> Unit,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    class Document(val port: WebExtension.Port, val origin: URI) {
        val topLevel: Boolean get() = port.sender.isTopLevel
        var address: String? = null
        var hasMedia = false
        var keyPermissionRevision = 0L
    }

    private class Pending(val document: Document, val receive: (JSONObject?) -> Boolean, val timeout: Runnable?)

    private val handler = Handler(Looper.getMainLooper())
    private val documents = linkedMapOf<WebExtension.Port, Document>()
    private val requests = mutableMapOf<Long, Pending>()
    private var nextRequest = 0L
    private var closed = false
    var revision = 0L
        private set

    private val priorProgress = session.progressDelegate
    private val priorNavigation = session.navigationDelegate
    private val priorPermission = session.permissionDelegate
    private val progress = observeDelegate(GeckoSession.ProgressDelegate::class.java,
        priorProgress ?: object : GeckoSession.ProgressDelegate {}) { name, _ ->
        if (name == "onPageStart") {
            revision++
            navigationStarted()
            release()
        }
    }
    private val navigation = observeDelegate(GeckoSession.NavigationDelegate::class.java,
        priorNavigation ?: object : GeckoSession.NavigationDelegate {}) { name, _ ->
        if (name == "onLocationChange") handler.post {
            documents.values.forEach { send(it, JSONObject().put("operation", "b36-presence")) }
            changed()
        }
    }
    private val permission = observeDelegate(PermissionDelegate::class.java,
        priorPermission ?: object : PermissionDelegate {}, after = ::observeKeyPermission)

    init {
        session.progressDelegate = progress
        session.navigationDelegate = navigation
        session.permissionDelegate = permission
        session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP)
    }

    fun root(address: String) = documents.values.lastOrNull { it.topLevel && it.address == address }

    fun frames() = documents.values.filter { it.address != null }

    fun contains(document: Document) = documents[document.port] === document

    private fun observeKeyPermission(name: String, args: Array<out Any?>, result: Any?) {
        if (name != "onContentPermissionRequest" || result !is GeckoResult<*>) return
        val permission = args[1] as PermissionDelegate.ContentPermission
        if (permission.privateMode || permission.permission != PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS) return
        val origin = webMediaAddress(permission.uri)?.let(::mediaDocumentOrigin) ?: return
        val affected = documents.values.filter { it.origin == origin }.associateWith { it.address }
        val atRequest = revision
        result.accept({ value ->
            if (value == PermissionDelegate.ContentPermission.VALUE_ALLOW) handler.post {
                if (!closed && revision == atRequest) affected.forEach { (document, address) ->
                    if (contains(document) && document.address == address) document.keyPermissionRevision++
                }
            }
        }, {})
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        val origin = webMediaAddress(sender.url)?.let(::mediaDocumentOrigin)
        if (closed || origin == null || sender.session !== session || sender.webExtension.id != EXTENSION_ID ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
            !sender.isTopLevel && documents.size >= 64) {
            runCatching { port.disconnect() }
            return
        }
        val document = Document(port, origin)
        documents[port] = document
        port.setDelegate(this)
        send(document, JSONObject().put("operation", "b36-presence"))
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val document = documents[port] ?: return
        if (message !is String || message.length > 360_000) return
        val data = runCatching { JSONObject(message) }.getOrNull() ?: return
        when (data.optString("type")) {
            "b36-media-present" -> {
                val address = webMediaAddress(data.optString("address")) ?: return
                if (mediaDocumentOrigin(address) != document.origin) return
                document.address = address.toASCIIString()
                document.hasMedia = data.optBoolean("present")
                changed()
            }
            "reply" -> {
                val id = data.optLong("request", -1)
                val pending = requests[id]?.takeIf { it.document === document } ?: return
                if (pending.receive(data)) forget(id)
            }
        }
    }

    override fun onDisconnect(port: WebExtension.Port) {
        val document = documents.remove(port) ?: return
        requests.filterValues { it.document === document }.keys.toList().forEach(::cancel)
        changed()
    }

    fun request(
        document: Document,
        operation: String,
        data: JSONObject,
        timeoutMs: Long = 12_000L,
        receive: (JSONObject?) -> Boolean,
    ): Long {
        val id = ++nextRequest
        val timeout = if (timeoutMs > 0) Runnable { cancel(id) } else null
        requests[id] = Pending(document, receive, timeout)
        if (timeout != null) handler.postDelayed(timeout, timeoutMs)
        if (!send(document, data.put("operation", operation).put("request", id))) cancel(id)
        return id
    }

    fun send(document: Document, data: JSONObject): Boolean = contains(document) &&
        runCatching { document.port.postMessage(data) }.isSuccess

    fun release() {
        requests.keys.toList().forEach(::cancel)
        documents.values.forEach { send(it, JSONObject().put("operation", "b36-release")) }
    }

    fun forget(id: Long) { requests.remove(id)?.timeout?.let(handler::removeCallbacks) }

    private fun cancel(id: Long) {
        val pending = requests.remove(id) ?: return
        pending.timeout?.let(handler::removeCallbacks)
        pending.receive(null)
    }

    override fun close() {
        if (closed) return
        closed = true
        release()
        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
        if (session.progressDelegate === progress) session.progressDelegate = priorProgress
        if (session.navigationDelegate === navigation) session.navigationDelegate = priorNavigation
        if (session.permissionDelegate === permission) session.permissionDelegate = priorPermission
        val disconnected = documents.keys.toList()
        documents.clear()
        disconnected.forEach { runCatching { it.disconnect() } }
    }
}

/** Forward every Gecko callback, including Java default methods on the original delegate. */
private fun <T> observeDelegate(
    type: Class<T>,
    original: T,
    after: (String, Array<out Any?>, Any?) -> Unit = { _, _, _ -> },
    before: (String, Array<out Any?>) -> Unit = { _, _ -> },
): T =
    checkNotNull(type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
        val parameters = args ?: emptyArray()
        before(method.name, parameters)
        try {
            method.invoke(original, *parameters).also { after(method.name, parameters, it) }
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
        }
    }))
