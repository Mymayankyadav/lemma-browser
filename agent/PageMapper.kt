// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.lemma.browser.securefill.SecureCodeReceipt
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture

/** The extension sends JSON text so GeckoBundle preserves nested arrays and mixed field types. */
internal fun decodeGeckoPortMessage(message: Any): JSONObject? {
    if (message !is String) return null
    return try { JSONObject(message) } catch (_: JSONException) { null }
}

/** GeckoView 145 also shuts down the dispatcher when a peer disconnect is already queued. */
internal fun WebExtension.Port.requestPeerClose() {
    runCatching { postMessage(JSONObject().put("type", "close-port")) }
}

enum class PageScope(val wireName: String) { VIEWPORT("viewport"), PAGE("page"), ELEMENT("element") }

data class PageRead(
    val scope: PageScope = PageScope.VIEWPORT,
    val element: String? = null,
    val snapshot: String? = null,
    val sinceLast: String? = null,
    val screenshot: Boolean = false,
)

/** The JSON is untrusted page data. The optional bitmap contains only the redacted thumbnail. */
data class MappedPage(val data: JSONObject, val screenshot: Bitmap? = null) {
    internal var snapshotProof: PageMapper.SnapshotProof? = null
    internal var sourceProof: DisplayOriginProof? = null
    internal fun displayOrigin(page: URI): String? = sourceProof?.origin?.takeIf { it == page.screenedDriveOrigin() }
    internal fun tabLabel(page: URI): String {
        val title = data.optString("title")
        val publicOrigin = displayOrigin(page) != null
        if (title.isEmpty()) return if (publicOrigin) page.host else ""
        return title.takeUnless { !publicOrigin && it.contains(page.host, ignoreCase = true) }.orEmpty()
    }
}

/** A negative report revokes every user of this document's previous public origin. */
internal class DisplayOriginProof(origin: String) {
    var origin: String? = origin
        private set
    fun revoke() { origin = null }
}

/** One mapper per owned GeckoSession. Construct, use and close it on the UI thread. */
class PageMapper(
    private val session: GeckoSession,
    private val extension: WebExtension,
    private val allowsDocument: (URI) -> Boolean,
    private val currentDocument: (() -> URI?)? = null,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    internal class SnapshotProof(val snapshot: String, val document: String, val epoch: Long, val mapper: Any)
    internal class ReadPublication(val snapshot: SnapshotProof, val sourceProof: DisplayOriginProof?)
    internal class SecureDelivery(val source: WebExtension.Port, val ticket: Int, finalCodeDigit: Boolean) {
        val settled = CompletableFuture<Unit>()
        val completion = SecureCodeReceipt(source, finalCodeDigit)
        var connected = true
        var rendererWatch: AutoCloseable? = null
    }

    companion object {
        private const val EXTENSION_ID = "page-map@lemma.invalid"
        private const val NATIVE_APP = "lemma.page_map"
        private const val TIMEOUT_MS = 3_000L

        fun install(runtime: GeckoRuntime): GeckoResult<WebExtension> {
            val controller = runtime.webExtensionController
            return controller.ensureBuiltIn("resource://android/assets/lemma-page-map/", EXTENSION_ID).then { extension ->
                controller.setAllowedInPrivateBrowsing(checkNotNull(extension), true)
            }
        }
    }

    private data class Pending(val result: CompletableFuture<JSONObject>, val timeout: Runnable)
    private data class SecureReceipt(val delivery: SecureDelivery, val requiresClear: Boolean)
    private val handler = Handler(Looper.getMainLooper())
    private val pending = mutableMapOf<Int, Pending>()
    private val secureDeliveries = mutableSetOf<SecureDelivery>()
    private val secureReceipts = mutableMapOf<Int, SecureReceipt>()
    private val editorInvalidations = mutableMapOf<Int, () -> Unit>()
    private val mapperIdentity = Any()
    private var sequence = 0
    private var port: WebExtension.Port? = null
    private val secureRenderers = SecureRendererReceipts.tracker
    private var closed = false
    // The debug fixture observes proof stages without retaining page data, pixels or input.
    internal var onProofResult: ((String, String) -> Unit)? = null

    val isReady: Boolean get() = port != null
    private var originProof: DisplayOriginProof? = null
    internal var secureFillEnabled = false
    internal var documentEpoch = 0L
        private set

    init {
        require(extension.id == EXTENSION_ID)
        session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP)
    }

    fun read(request: PageRead = PageRead(), view: GeckoView? = null): CompletableFuture<MappedPage> {
        val active = port ?: return failed("No active page map")
        val epoch = documentEpoch
        val options = JSONObject().put("scope", request.scope.wireName)
            .put("element", request.element).put("snapshot", request.snapshot).put("sinceLast", request.sinceLast)
            .put("secureFill", secureFillEnabled)
        return send(active, "read", options).whenComplete { _, failure ->
            if (failure != null && port === active) updateOrigin(null)
        }.thenCompose { reply ->
            val data = reply.getJSONObject("data")
            val document = reply.getString("document")
            val proof = SnapshotProof(data.getString("id"), document, epoch, mapperIdentity)
            updateOrigin(URI(document).screenedDriveOrigin(data.opt("originVisible") == true))
            fun mapped(bitmap: Bitmap?) = MappedPage(data, bitmap).also { it.snapshotProof = proof }
            if (!request.screenshot || view == null) CompletableFuture.completedFuture(mapped(null))
            else capture(active, view, JSONObject().put("readSnapshot", proof.snapshot)).thenApply(::mapped)
        }
    }

    internal fun validateRead(page: MappedPage): CompletableFuture<ReadPublication?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        val proof = page.snapshotProof ?: return CompletableFuture.completedFuture(null)
        if (proof.mapper !== mapperIdentity || proof.epoch != documentEpoch || page.data.opt("id") != proof.snapshot) {
            return CompletableFuture.completedFuture(null)
        }
        return send(active, "read-validate", JSONObject().put("snapshot", proof.snapshot)).handle { reply, failure ->
            val data = reply?.optJSONObject("data")
            val visible = data?.opt("originVisible") as? Boolean
            if (failure != null || port !== active || proof.epoch != documentEpoch || reply?.opt("document") != proof.document ||
                data?.opt("snapshot") != proof.snapshot || visible == null || page.data.opt("originVisible") != visible
            ) {
                if (port === active) updateOrigin(null)
                null
            } else ReadPublication(proof, updateOrigin(URI(proof.document).screenedDriveOrigin(visible)))
        }
    }

    internal fun proofFor(origin: String?): DisplayOriginProof? = originProof?.takeIf { it.origin == origin }

    private fun updateOrigin(origin: String?): DisplayOriginProof? {
        if (originProof?.origin != origin) {
            originProof?.revoke()
            originProof = origin?.let(::DisplayOriginProof)
        }
        return originProof
    }

    internal fun input(
        operation: String, options: JSONObject, delivery: SecureDelivery? = null,
    ): CompletableFuture<JSONObject> {
        require(delivery == null || operation == "secure-commit")
        val active = port
        if (active == null || delivery != null && delivery.source !== active) {
            // This commit has not been sent to any renderer.
            delivery?.let(::settleSecureDelivery)
            return failed("No active page map")
        }
        val proof = originProof
        return send(active, "input-$operation", options, delivery).whenComplete { _, failure ->
            if (failure != null) {
                // An input request can change the origin's privacy before its reply arrives.
                if (port === active) updateOrigin(null)
                proof?.revoke()
            }
        }
    }

    internal fun trackSecureDelivery(ticket: Int, renderer: String, finalCodeDigit: Boolean = false): SecureDelivery? {
        val source = port ?: return null
        val delivery = SecureDelivery(source, ticket, finalCodeDigit)
        val watch = secureRenderers.watch(renderer) {
            delivery.connected = false
            if (port === source) invalidateDocument()
            settleSecureDelivery(delivery)
        } ?: return null
        delivery.rendererWatch = watch
        secureDeliveries.add(delivery)
        return delivery
    }

    internal fun revokeSecureInput(ticket: Int, epoch: Long, delivery: SecureDelivery?) {
        val source = delivery?.source ?: port?.takeIf { documentEpoch == epoch } ?: return
        val outstanding = delivery?.takeIf(secureDeliveries::contains)
        if (outstanding?.connected == false || outstanding == null && source !== port) return
        // This fence belongs to the port that could still deliver the edit.
        // Keep it independent of the ordinary request limit and reply timeout.
        val id = ++sequence
        val options = JSONObject().put("ticket", ticket)
        if (outstanding != null) secureReceipts[id] = SecureReceipt(outstanding, requiresClear = true)
        runCatching {
            source.postMessage(JSONObject().put("request", id).put("operation", "input-secure-clear").put("options", options))
        }.onFailure { secureReceipts.remove(id) }
    }

    internal fun settleSecureDelivery(delivery: SecureDelivery) {
        if (!secureDeliveries.remove(delivery)) return
        delivery.rendererWatch?.close()
        delivery.rendererWatch = null
        secureReceipts.values.removeAll { it.delivery === delivery }
        val source = delivery.source
        if (delivery.connected && source !== port && secureDeliveries.none { it.source === source }) source.requestPeerClose()
        delivery.settled.complete(Unit)
    }

    internal fun holdRequest(token: String, target: StepTarget): CompletableFuture<Boolean> {
        val active = port ?: return CompletableFuture.completedFuture(false)
        val display = JSONObject().put("ref", target.ref.ref).put("snapshot", target.ref.snapshotId).put("name", target.name)
        return send(active, "hold-request", JSONObject().put("token", token).put("target", display)).thenApply { it.optBoolean("data") }
    }

    internal fun crop(view: GeckoView, target: ElementRef, rect: TargetRect, request: RequestApprovalLease? = null): CompletableFuture<Bitmap?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        val coordinates = JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom))
        val crop = JSONObject().put("ref", target.ref).put("snapshot", target.snapshotId).put("rect", coordinates)
        val options = JSONObject().put("crop", crop).put("requestCrop", request != null)
        return capture(active, view, options, retries = if (request != null) 2 else 0) { mask, bitmap, proof ->
            mask.crop(bitmap, rect)?.let { image ->
                if (request == null || request.bindPreviewCrop(proof)) image else {
                    image.recycle()
                    null
                }
            }
        }
    }

    private fun capture(
        active: WebExtension.Port,
        view: GeckoView,
        options: JSONObject = JSONObject(),
        retries: Int = 0,
        transform: (ScreenshotMask, Bitmap, String) -> Bitmap? = { mask, bitmap, _ -> mask.blur(bitmap) },
    ): CompletableFuture<Bitmap?> {
        var invalidated = false
        fun current() = port === active && view.session === session && view.isShown
        return send(active, "capture-begin", options).thenCompose { before ->
            val plan = before.optJSONObject("data")
            val mask = plan?.let(ScreenshotMask::parse)
            val id = plan?.optString("id").orEmpty()
            if (mask == null || !id.matches(Regex("[0-9-]{7,43}")) || !current()) {
                return@thenCompose CompletableFuture.completedFuture(null)
            }
            paintedFrame(active, view, mask).thenCompose { bitmap ->
                send(active, "capture-end", JSONObject().put("id", id)).thenApply { after ->
                    invalidated = after.opt("data") == false
                    if (bitmap != null && current() && after.optBoolean("data")) transform(mask, bitmap, id) else null
                }.whenComplete { _, _ -> bitmap?.recycle() }
            }
        }.exceptionally { null }.thenCompose { image ->
            if (invalidated && retries > 0 && current()) capture(active, view, options, retries - 1, transform)
            else CompletableFuture.completedFuture(image)
        }
    }

    private fun paintedFrame(active: WebExtension.Port, view: GeckoView, mask: ScreenshotMask): CompletableFuture<Bitmap?> {
        val result = CompletableFuture<Bitmap?>()
        fun capture(attemptsLeft: Int) {
            if (port !== active || view.session !== session || !view.isShown) {
                result.complete(null)
                return
            }
            try {
                view.capturePixels().accept({ frame ->
                    val painted = frame != null && runCatching { mask.isPaintedIn(frame) }.getOrDefault(false)
                    onProofResult?.invoke("capture-pixels", if (painted) "painted" else "missing")
                    if (painted) result.complete(frame)
                    else {
                        frame?.recycle()
                        // Gecko's compositor can still return the previous frame after content's
                        // animation callback. Keep the same live mask and one-use witness.
                        if (frame != null && attemptsLeft > 1) handler.postDelayed({ capture(attemptsLeft - 1) }, 32)
                        else result.complete(null)
                    }
                }, { result.complete(null) })
            } catch (_: RuntimeException) {
                result.complete(null)
            }
        }
        capture(4)
        return result
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        val uri = runCatching { URI(sender.url) }.getOrNull()
        if (closed || sender.session !== session || sender.webExtension.id != EXTENSION_ID ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT || !sender.isTopLevel ||
            uri?.scheme !in setOf("https", "http") || uri?.host == null || uri.rawUserInfo != null || !allowsDocument(uri)
        ) {
            port.disconnect()
            return
        }
        invalidateDocument()
        this.port = port
        port.setDelegate(this)
    }

    internal fun onEditorInvalidated(ticket: Int, callback: () -> Unit): AutoCloseable {
        editorInvalidations[ticket] = callback
        return AutoCloseable { if (editorInvalidations[ticket] === callback) editorInvalidations.remove(ticket) }
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val reply = decodeGeckoPortMessage(message) ?: return
        if (reply.optString("event") == "secure-editor-retired") {
            val ticket = reply.optInt("ticket", -1)
            if (ticket < 1) return
            if (port === this.port) detach()
            secureDeliveries.filter { it.source === port && it.ticket == ticket }.forEach(::settleSecureDelivery)
            return
        }
        val id = reply.optInt("request", -1)
        val receipt = secureReceipts[id]
        val completedCode = receipt != null && !receipt.requiresClear &&
            receipt.delivery.completion.acknowledges(this.port, port, reply.opt("ok"), reply.opt("data"))
        if (receipt != null && receipt.delivery.source === port && reply.opt("ok") is Boolean) {
            secureReceipts.remove(id)
            // A reply from this edit's original port acknowledges completion even if the
            // displayed URI has changed. Retirement alone never implies a filled result.
            if (!receipt.requiresClear || reply.opt("ok") == true && reply.opt("data") == true) {
                settleSecureDelivery(receipt.delivery)
            }
        }
        if (port !== this.port) return
        val reported = runCatching { URI(reply.getString("document")) }.getOrNull()
        val matchesDocument = currentDocument == null || reported != null && reported == currentDocument.invoke()
        if (reply.optString("event") == "origin-visibility") {
            // This active port may always withdraw its proof, even during a same-document URI change.
            if (!reply.optBoolean("visible")) updateOrigin(null)
            else if (matchesDocument) updateOrigin(reported?.screenedDriveOrigin())
            return
        }
        if (reply.optString("event") == "editor-invalidated") {
            editorInvalidations.remove(reply.optInt("ticket", -1))?.invoke()
            return
        }
        val request = pending.remove(id) ?: return
        handler.removeCallbacks(request.timeout)
        if (completedCode) {
            if (!matchesDocument) updateOrigin(null)
            // Export only the exact final edit's Boolean receipt, never the changed URI.
            request.result.complete(JSONObject().put("data", true))
        } else if (matchesDocument && reply.optBoolean("ok")) request.result.complete(reply)
        else request.result.completeExceptionally(IllegalStateException("Page map request refused"))
    }

    override fun onDisconnect(port: WebExtension.Port) {
        secureReceipts.values.removeAll { it.delivery.source === port }
        secureDeliveries.filter { it.source === port }.forEach { it.connected = false }
        if (port === this.port) detach()
    }

    /** Hosts call this as soon as a top-level load starts. All refs from that document expire. */
    fun invalidateDocument() {
        val previous = port
        detach()
        if (previous != null && secureDeliveries.none { it.source === previous }) previous.requestPeerClose()
    }

    override fun close() {
        if (closed) return
        closed = true
        invalidateDocument()
        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
    }

    private fun detach() {
        documentEpoch++
        updateOrigin(null)
        port = null
        val invalidations = editorInvalidations.values.toList()
        editorInvalidations.clear()
        invalidations.forEach { it() }
        val outstanding = pending.values.toList()
        pending.clear()
        for (request in outstanding) {
            handler.removeCallbacks(request.timeout)
            request.result.completeExceptionally(IllegalStateException("Page map document changed"))
        }
    }

    private fun send(
        active: WebExtension.Port,
        operation: String,
        options: JSONObject = JSONObject(),
        delivery: SecureDelivery? = null,
    ): CompletableFuture<JSONObject> {
        if (port !== active || pending.size >= 8) {
            // The local preflight refused the commit before it could reach Gecko.
            delivery?.let(::settleSecureDelivery)
            return failed("Page map unavailable")
        }
        val id = ++sequence
        val future = CompletableFuture<JSONObject>()
        if (delivery != null) {
            // Keep this witness separate from the page request timeout so a late
            // authenticated receipt can still settle an interrupted edit.
            secureReceipts[id] = SecureReceipt(delivery, requiresClear = false)
        }
        onProofResult?.let { observe ->
            future.whenComplete { reply, failure ->
                val status = when (val data = reply?.opt("data")) {
                    is JSONObject -> when {
                        data.opt("eligible") == false -> "ineligible"
                        data.optBoolean("focusedEditor") -> "focused"
                        data.optBoolean("switchingEditor") -> "switching"
                        data.optString("waiting") in setOf("pointer", "release", "settling", "revoked", "focus") -> data.getString("waiting")
                        else -> "proved"
                    }
                    true -> "yes"
                    false -> when (val reason = reply.optString("captureReason")) {
                        "cleared", "mutation", "deadline", "beforetoggle", "fullscreenchange", "selectionchange",
                        "scroll", "resize", "input", "change", "pointerdown", "keydown", "plan", "ended", "replaced" -> reason
                        else -> "no"
                    }
                    "sensitive" -> "sensitive"
                    else -> if (failure == null) "absent" else "unavailable"
                }
                observe(operation, status)
            }
        }
        val deadline = Runnable {
            pending.remove(id)?.result?.completeExceptionally(IllegalStateException("Page map timed out"))
        }
        pending[id] = Pending(future, deadline)
        handler.postDelayed(deadline, TIMEOUT_MS)
        try {
            active.postMessage(JSONObject().put("request", id).put("operation", operation).put("options", options))
        } catch (error: RuntimeException) {
            handler.removeCallbacks(deadline)
            pending.remove(id)
            future.completeExceptionally(error)
        }
        return future
    }

    private fun <T> failed(reason: String): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(IllegalStateException(reason)) }
}
