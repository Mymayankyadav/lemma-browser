// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.lemma.browser.agent.frames.FrameMaps
import org.lemma.browser.agent.tabs.PersonalDriveTabs
import org.lemma.browser.agent.visual.PictureTake
import org.lemma.browser.agent.visual.PictureTries
import org.lemma.browser.securefill.SecureCodeReceipt
import org.lemma.browser.securefill.SecureReconnectProof
import org.lemma.browser.securefill.SecureRendererTracker
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference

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
    /** B48 Part A: draw numbered marks on the mapped controls in the screenshot. */
    val marks: Boolean = false,
    /** Retain this map for subsequent actions only if the caller receives it successfully. */
    val publish: Boolean = false,
) {
    internal var mediaInfo = false
        private set

    internal companion object {
        fun mediaInfo() = PageRead(PageScope.PAGE).apply { mediaInfo = true }
    }
}

// A client can cancel while child frames acknowledge their maps. The final check and
// commit must claim delivery before a synchronous completion callback can request another map.
internal typealias PinRead = (MappedPage, () -> Boolean) -> CompletableFuture<Unit>

private class PublishingRead(pin: PinRead) : CompletableFuture<MappedPage>() {
    private enum class Owner { OPEN, CALLER, DELIVERY }
    private val pending = AtomicReference(pin)
    private val owner = AtomicReference(Owner.OPEN)
    private fun claim(by: Owner): Boolean {
        pending.set(null)
        return owner.compareAndSet(Owner.OPEN, by)
    }

    // Completing a caller-owned future is never evidence of an audited read.
    override fun complete(value: MappedPage): Boolean = claim(Owner.CALLER) && super.complete(value)
    override fun completeExceptionally(ex: Throwable): Boolean = claim(Owner.CALLER) && super.completeExceptionally(ex)
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean =
        if (claim(Owner.CALLER)) super.cancel(mayInterruptIfRunning) else isCancelled

    private fun refuse(failure: Throwable) {
        // A concurrent cancel may have claimed the reply just before super.cancel runs.
        if (claim(Owner.DELIVERY) || owner.get() == Owner.DELIVERY) super.completeExceptionally(failure)
    }

    fun deliver(value: MappedPage, publish: (MappedPage) -> MappedPage): Boolean {
        val pin = pending.getAndSet(null) ?: return false
        if (isDone) return false
        try {
            pin(value) { claim(Owner.DELIVERY) }.thenApply { publish(value) }.whenComplete { delivered, failure ->
                if (failure == null) super.complete(delivered)
                else {
                    value.screenshot?.recycle()
                    refuse(failure)
                }
            }
        } catch (failure: RuntimeException) {
            refuse(failure)
            return false
        }
        return true
    }
}

internal fun PageRead.reply(personalCurrent: (() -> Boolean)? = null, pin: PinRead): CompletableFuture<MappedPage> = when {
    publish && !mediaInfo -> PublishingRead(pin)
    // A synchronous audit callback can withdraw a grant even on a read without pinning.
    personalCurrent != null -> PublishingRead { _, claim ->
        check(personalCurrent() && claim()) { "Personal read grant changed" }
        CompletableFuture.completedFuture(Unit)
    }
    else -> CompletableFuture()
}

internal fun CompletableFuture<MappedPage>.deliverRead(page: MappedPage, publish: (MappedPage) -> MappedPage = { it }): Boolean =
    if (this is PublishingRead) deliver(page, publish) else complete(publish(page))

internal fun CompletableFuture<MappedPage>.deliverTo(
    reply: CompletableFuture<MappedPage>, publish: (MappedPage) -> MappedPage = { it },
): CompletableFuture<MappedPage> {
    whenComplete { page, failure ->
        if (failure != null) reply.completeExceptionally(failure)
        else if (!reply.deliverRead(page, publish)) page.screenshot?.recycle()
    }
    return reply
}

/** The JSON is untrusted page data. The optional bitmap contains only the redacted thumbnail. */
/** [visual] is B48 Part A's screenshot for Claude (PageRead.screenshot); [screenshot] stays the masked bitmap of older callers. */
data class MappedPage(
    val data: JSONObject,
    val screenshot: Bitmap? = null,
    val visual: org.lemma.browser.agent.visual.DriveScreenshot? = null,
) {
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
    internal class SnapshotProof(
        val snapshot: String, val document: String, val epoch: Long, val mapper: Any,
        val personalScope: PersonalDriveTabs.Scope?,
    )

    // Bound once by the Personal session creator. A missing grant never falls back to a Private read.
    private var personalScope: (() -> PersonalDriveTabs.Scope?)? = null

    internal fun restrictPersonalReads(scope: () -> PersonalDriveTabs.Scope?) {
        check(personalScope == null)
        personalScope = scope
    }

    private fun PersonalDriveTabs.Scope.wire(): JSONObject {
        // The extension can refuse work while a frame reply is in flight. Native rechecks the
        // monotonic authority as well, including after capture, validation and provisional pins.
        val remaining = expiresAt - SystemClock.elapsedRealtime()
        return JSONObject().put("top", top.value).put("origins", JSONArray(origins))
            .put("revision", revision.toString()).put("until", System.currentTimeMillis() + remaining)
    }

    internal class ReadPublication(
        val snapshot: SnapshotProof,
        val sourceProof: DisplayOriginProof?,
        /** Only internal read validation can authorize a local picture. The untrusted map cannot. */
        val localPicture: Boolean = false,
    )
    internal class SecureDelivery(
        val source: WebExtension.Port, val ticket: Int, documentKey: String, finalCodeDigit: Boolean,
    ) {
        val settled = CompletableFuture<Unit>()
        val completion = SecureCodeReceipt(source, finalCodeDigit)
        val reconnect = SecureReconnectProof(source, documentKey)
        var connected = true
        var rendererWatch: AutoCloseable? = null
    }

    companion object {
        private const val EXTENSION_ID = "page-map@lemma.invalid"
        private const val NATIVE_APP = "lemma.page_map"
        private const val TIMEOUT_MS = 3_000L
        private val SECURE_EFFECTS = setOf("secure-start", "secure-prove", "secure-password", "secure-commit")

        fun install(runtime: GeckoRuntime): GeckoResult<WebExtension> {
            val controller = runtime.webExtensionController
            return controller.ensureBuiltIn("resource://android/assets/lemma-page-map/", EXTENSION_ID).then { extension ->
                controller.setAllowedInPrivateBrowsing(checkNotNull(extension), true)
            }
        }
    }

    private data class Pending(val result: CompletableFuture<JSONObject>, val timeout: Runnable)
    private data class SecureReceipt(
        val delivery: SecureDelivery, val port: WebExtension.Port, val requiresClear: Boolean,
    )
    private val handler = Handler(Looper.getMainLooper())
    private val pending = mutableMapOf<Int, Pending>()
    private val secureDeliveries = mutableSetOf<SecureDelivery>()
    private val secureReceipts = mutableMapOf<Int, SecureReceipt>()
    private val editorInvalidations = mutableMapOf<Int, () -> Unit>()
    private val mapperIdentity = Any()
    private var sequence = 0
    private var port: WebExtension.Port? = null
    private var secureDocumentKey: String? = null
    private val secureRenderers = SecureRendererReceipts.tracker
    private var closed = false
    private var receiverClosed = false
    // The debug fixture observes proof stages without retaining page data, pixels or input.
    internal var onProofResult: ((String, String) -> Unit)? = null
    // Debug fixtures can hold one reply without blocking Gecko's native gesture event loop.
    internal var proofReplyDelayMillis: ((String) -> Long)? = null

    val isReady: Boolean get() = !closed && port != null
    private var originProof: DisplayOriginProof? = null
    internal var secureFillEnabled = false
    internal var documentEpoch = 0L
        private set

    init {
        require(extension.id == EXTENSION_ID)
        session.webExtensionController.setMessageDelegate(extension, this, NATIVE_APP)
    }

    fun read(request: PageRead = PageRead(), view: GeckoView? = null): CompletableFuture<MappedPage> {
        val staged = readStaged(request, view)
        return if (request.publish) staged.deliverTo(request.reply { page, claim -> publishSnapshot(page, claim) { true } }) else staged
    }

    // Guarded seats must finish the lease, audit and any payment checks before delivering a map.
    internal fun readStaged(request: PageRead, view: GeckoView?) = read(request, view, false)

    internal fun readOwnerTop(request: PageRead): CompletableFuture<MappedPage> {
        if (personalScope == null || request.scope == PageScope.ELEMENT || request.mediaInfo ||
            request != PageRead(request.scope)) return failed("Owner top only")
        return read(request, null, false, ownerOnly = true)
    }

    private var publicationEpoch = 0L

    internal fun publishSnapshot(page: MappedPage, claim: () -> Boolean, authorized: () -> Boolean): CompletableFuture<Unit> {
        val proof = checkNotNull(page.snapshotProof)
        val active = checkNotNull(port)
        val generation = publicationEpoch
        fun current() = !closed && active === port && generation == publicationEpoch &&
            proof.personalScope == personalScope?.invoke() &&
            proof.mapper === mapperIdentity && proof.epoch == documentEpoch && proof.snapshot == page.data.opt("id") &&
            (currentDocument == null || currentDocument.invoke() == URI(proof.document))
        check(current() && authorized())
        // Child and top provisional pins are acknowledged together. A false result, timeout,
        // cancellation or revoked read restores the previous publication in this same document.
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        return send(active, "read-publish", JSONObject().put("snapshot", proof.snapshot)).handle { reply, failure ->
            val commit = failure == null && reply?.opt("data") == true &&
                runCatching { authorized() && current() }.getOrDefault(false) && SystemClock.elapsedRealtime() < deadline && claim()
            if (active === port && generation == publicationEpoch) {
                active.postMessage(JSONObject().put("type", "drive-snapshot").put("snapshot", proof.snapshot).put("commit", commit))
            }
            check(commit) { "Page map publication refused" }
        }
    }

    internal fun releaseSnapshot() {
        publicationEpoch++
        runCatching { port?.postMessage(JSONObject().put("type", "drive-snapshot").put("snapshot", JSONObject.NULL)) }
    }

    internal fun readReview(): CompletableFuture<MappedPage> = read(PageRead(PageScope.PAGE), null, true)

    /** Only the owned browser supplies a visual builder; the legacy masked thumbnail is unchanged. */
    internal fun readVisual(
        request: PageRead,
        view: GeckoView,
        canCapture: () -> Boolean,
        visual: (Bitmap, ScreenshotMask, JSONObject) -> org.lemma.browser.agent.visual.DriveScreenshot?,
    ): CompletableFuture<MappedPage> = read(request, view, false, canCapture, visual)

    private fun read(
        request: PageRead,
        view: GeckoView?,
        reviewOnly: Boolean,
        canCapture: () -> Boolean = { true },
        visual: ((Bitmap, ScreenshotMask, JSONObject) -> org.lemma.browser.agent.visual.DriveScreenshot?)? = null,
        ownerOnly: Boolean = false,
    ): CompletableFuture<MappedPage> {
        val active = port ?: run {
            Log.w("B48", "read dropped: no active page-map port")
            return failed("No active page map")
        }
        val epoch = documentEpoch
        val scope = personalScope?.invoke()
        if (!ownerOnly && personalScope != null && scope == null) return failed("Personal read grant required")
        val options = JSONObject().put("scope", request.scope.wireName)
            .put("element", request.element).put("snapshot", request.snapshot).put("sinceLast", request.sinceLast)
            .put("secureFill", secureFillEnabled)
        if (ownerOnly) options.put("personalRead", JSONObject().put("ownerTop", true))
        else if (scope != null) options.put("personalRead", scope.wire())
        // A screenshot always needs the in-view frames (for the black-out) and rects (for marks); marks are drawn on request.
        if (request.screenshot && visual != null) options.put("screenshotMarks", true)
        val operation = when {
            reviewOnly -> "read-review"
            request.mediaInfo -> "media-info"
            else -> "read"
        }
        return send(active, operation, options).whenComplete { _, failure ->
            if (failure != null && port === active) updateOrigin(null)
        }.thenCompose { reply ->
            val data = reply.getJSONObject("data")
            val document = reply.getString("document")
            check(scope == personalScope?.invoke())
            val proof = SnapshotProof(data.getString("id"), document, epoch, mapperIdentity, scope)
            updateOrigin(URI(document).screenedDriveOrigin(data.opt("originVisible") == true))
            fun mapped(bitmap: Bitmap?) = MappedPage(data, bitmap).also { it.snapshotProof = proof }
            if (!request.screenshot || view == null || !canCapture()) {
                if (request.screenshot) Log.w("B48", "screenshot dropped: view unavailable or capture authority changed")
                CompletableFuture.completedFuture(mapped(null))
            }
            else if (visual == null) capture(active, view, JSONObject().put("readSnapshot", proof.snapshot)).thenApply(::mapped)
            else {
                var verifiedMask: ScreenshotMask? = null
                // B48: one verified frame yields two images. The legacy blurred thumbnail stays the
                // page's `screenshot`; the Drive screenshot Claude points at is the full-resolution
                // copy with every mask rectangle painted solid (ScreenshotMask.cover).
                var blurred: Bitmap? = null
                capture(active, view, JSONObject().put("readSnapshot", proof.snapshot)) { mask, source, _ ->
                    if (!canCapture()) {
                        Log.w("B48", "screenshot transform dropped: capture authority changed")
                        null
                    } else {
                        verifiedMask = mask
                        blurred = try { mask.blur(source) } catch (_: RuntimeException) { null }
                        val solid = try { mask.cover(source) } catch (_: RuntimeException) { null }
                        if (blurred == null) Log.w("B48", "screenshot blur failed")
                        if (solid == null) Log.w("B48", "screenshot solid cover failed")
                        solid ?: blurred
                    }
                }.thenApply { image ->
                    val mask = verifiedMask
                    val legacy = blurred
                    blurred = null
                    val solid = image?.takeUnless { it === legacy }
                    if (image == null || mask == null || !canCapture() || epoch != documentEpoch || port !== active) {
                        Log.w("B48", "screenshot publication dropped: image=${image != null}, mask=${mask != null}, authority=${canCapture()}, epoch=${epoch == documentEpoch}, port=${port === active}")
                        legacy?.recycle()
                        solid?.recycle()
                        mapped(null)
                    } else {
                        val screenshot = if (solid == null) null else try {
                            visual(solid, mask, data)
                        } catch (_: RuntimeException) {
                            null
                        } finally {
                            solid.recycle()
                        }
                        if (screenshot == null) Log.w("B48", "visual screenshot dropped: solid image or visual builder unavailable")
                        MappedPage(data, legacy, screenshot).also { it.snapshotProof = proof }
                    }
                }
            }
        }
    }

    /**
     * B48 Part B · a fresh, full-resolution capture of the view with every mask rectangle painted solid, for the
     * point step's region check. It is compared and recycled by the caller and never published or retained.
     * This is one try. The caller decides whether a lost one is taken again.
     */
    internal fun freshCover(view: GeckoView, canCapture: () -> Boolean): CompletableFuture<PictureTake<Pair<Bitmap, ScreenshotMask>>> {
        val active = port ?: run {
            Log.w("B48", "fresh cover dropped: no active port")
            return CompletableFuture.completedFuture(PictureTake.of(null))
        }
        var verified: ScreenshotMask? = null
        return captureOnce(active, view, JSONObject()) { mask, source, _ ->
            if (!canCapture()) null else mask.cover(source)?.also { verified = mask }
        }.thenApply { taken ->
            val bitmap = taken.picture
            val mask = verified
            if (bitmap == null || mask == null || !canCapture() || port !== active) {
                Log.w("B48", "fresh cover dropped: image=${bitmap != null}, mask=${mask != null}, authority=${canCapture()}, port=${port === active}")
                bitmap?.recycle()
                if (taken.lost != null) PictureTake.lost(taken.lost) else PictureTake.of(null)
            } else PictureTake.of(bitmap to mask)
        }
    }

    /** B48 Part A · every iframe in view with the origin the browser holds for it, as the screenshot black-fills them. */
    internal fun frameBoxes(): CompletableFuture<JSONArray?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        val options = JSONObject()
        val scope = personalScope?.let { it() ?: return CompletableFuture.completedFuture(null) }
        if (scope != null) options.put("personalRead", scope.wire())
        return send(active, "frame-boxes", options).handle { reply, _ ->
            if (scope == personalScope?.invoke()) reply?.optJSONArray("data") else null
        }
    }

    /** B48 Part C · the page's settle witness: `start`, `sample` or `stop`. Null is no evidence. */
    internal fun settle(operation: String): CompletableFuture<JSONObject?> {
        require(operation == "start" || operation == "sample" || operation == "stop")
        val active = port ?: return CompletableFuture.completedFuture(null)
        // Stop is cleanup and must still run after revocation. Start and sample read page content.
        if (operation == "stop") return send(active, "settle-stop").handle { reply, _ -> reply?.optJSONObject("data") }
        val scope = personalScope?.let { it() ?: return CompletableFuture.completedFuture(null) }
        val epoch = documentEpoch
        val options = JSONObject()
        if (scope != null) options.put("personalRead", scope.wire())
        return send(active, "settle-$operation", options).handle { reply, _ ->
            if (port === active && documentEpoch == epoch && scope == personalScope?.invoke()) {
                reply?.optJSONObject("data")
            } else null
        }
    }

    internal fun mediaDownloadProof(destination: URI): CompletableFuture<MediaDownloadEvidence?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        return send(active, "media-download-proof", JSONObject().put("destination", destination.toASCIIString()))
            .handle { reply, _ ->
                reply?.optJSONObject("data")?.takeIf { it.opt("direct") == true }?.let {
                    MediaDownloadEvidence(it.opt("licenceHint") == true)
                }
            }
    }

    internal fun validateRead(page: MappedPage): CompletableFuture<ReadPublication?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        val proof = page.snapshotProof ?: return CompletableFuture.completedFuture(null)
        if (proof.personalScope != personalScope?.invoke() || proof.mapper !== mapperIdentity || proof.epoch != documentEpoch || page.data.opt("id") != proof.snapshot) {
            return CompletableFuture.completedFuture(null)
        }
        return send(active, "read-validate", JSONObject().put("snapshot", proof.snapshot)).handle { reply, failure ->
            val data = reply?.optJSONObject("data")
            val visible = data?.opt("originVisible") as? Boolean
            if (failure != null || proof.personalScope != personalScope?.invoke() || port !== active || proof.epoch != documentEpoch || reply?.opt("document") != proof.document ||
                data?.opt("snapshot") != proof.snapshot || visible == null || page.data.opt("originVisible") != visible
            ) {
                if (port === active) updateOrigin(null)
                null
            } else ReadPublication(proof, updateOrigin(URI(proof.document).screenedDriveOrigin(visible)),
                page.visual != null && data?.opt("localPicture") == true)
        }
    }

    /** Fixed local fields from the Owner's current top document. No public map, pins, frames or screenshot. */
    internal fun ownerOrder(document: URI, epoch: Long, current: () -> Boolean): CompletableFuture<Map<String, String>?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        fun same() = !closed && port === active && epoch == documentEpoch && current() &&
            currentDocument?.invoke() == document
        if (!same()) return CompletableFuture.completedFuture(null)
        val options = JSONObject().put("personalRead", JSONObject().put("ownerTop", true))
        return send(active, "owner-order", options, beforePost = ::same).handle { reply, failure ->
            if (failure != null || !same() || reply?.opt("document") != document.toString()) return@handle null
            val fields = reply.optJSONObject("data") ?: return@handle null
            buildMap {
                for (key in listOf("order", "shop", "arrival")) {
                    val value = fields.opt(key) as? String ?: continue
                    if (value.isNotBlank() && value.length <= 120 && value.none {
                        it.isISOControl() || it.category == CharCategory.FORMAT || it in '\u2028'..'\u2029'
                    }) put(key, value)
                }
            }
        }
    }

    /** Device-only cursor placement. The fixed operation accepts an existing reference, never words. */
    internal fun focusOwnerMessage(field: ElementRef, document: URI, epoch: Long): CompletableFuture<Boolean> {
        val active = port ?: return CompletableFuture.completedFuture(false)
        if (closed || epoch != documentEpoch || currentDocument?.invoke()?.let { it != document } == true)
            return CompletableFuture.completedFuture(false)
        return send(active, "owner-message-focus", JSONObject().put("snapshot", field.snapshotId).put("ref", field.ref))
            .handle { reply, error ->
                error == null && port === active && documentEpoch == epoch && !closed &&
                    reply?.opt("document") == document.toString() && reply?.opt("data") == true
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

    /** Only a native, approved claim can invoke the isolated file transaction. */
    internal fun approvedFile(operation: String, options: JSONObject, dispatch: (() -> Boolean)?): CompletableFuture<JSONObject> {
        require(operation in setOf("probe", "chunk", "commit", "verify", "retire"))
        require((operation == "commit") == (dispatch != null))
        val active = port ?: return failed("No active page map")
        return send(active, "approved-file-$operation", options, beforePost = dispatch)
            .thenApply { it.getJSONObject("data") }
    }

    internal fun input(
        operation: String, options: JSONObject, delivery: SecureDelivery? = null,
    ): CompletableFuture<JSONObject> {
        require(delivery == null || operation in SECURE_EFFECTS)
        val active = port
        if (active == null || delivery != null && delivery.source !== active) {
            // This commit has not been sent to any renderer.
            delivery?.let(::settleSecureDelivery)
            return failed("No active page map")
        }
        val proof = originProof
        return send(active, "input-$operation", options, delivery).thenApply { reply ->
            // Constant categories only. Never log an editor, a target, or a frame address.
            when (operation) {
                "prepare", "point-prepare", "validate", "hit", "prove" -> {
                    val data = reply.optJSONObject("data")
                    if (data == null || data.opt("eligible") == false) {
                        Log.w("B48", FrameMaps.refusalLine(operation, reply.optString("frameRefusal"), reply.optString("frameDetail")))
                    }
                }
                "commit" -> if (reply.opt("data") != true) Log.w("B48", "Editor transaction refused")
            }
            if (operation == "secure-prepare") {
                reply.optJSONObject("data")?.let { data ->
                    val key = documentKey(data.opt("secureDocument"))
                    check(port === active && key != null && bindSecureDocument(key)) { "Unbound secure editor document" }
                }
            }
            reply
        }.whenComplete { _, failure ->
            if (failure != null) {
                // An input request can change the origin's privacy before its reply arrives.
                if (port === active) updateOrigin(null)
                proof?.revoke()
            }
        }
    }

    internal fun trackSecureDelivery(ticket: Int, renderer: String, finalCodeDigit: Boolean = false): SecureDelivery? {
        if (closed) return null
        val source = port ?: return null
        val documentKey = secureDocumentKey ?: return null
        val delivery = SecureDelivery(source, ticket, documentKey, finalCodeDigit)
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
        val outstanding = delivery?.takeIf(secureDeliveries::contains)
        if (outstanding != null) {
            requestSecureRetirement(outstanding)
            return
        }
        val source = delivery?.source ?: port?.takeIf { documentEpoch == epoch } ?: return
        if (!closed && source === port) requestSecureClear(source, ticket, null)
    }

    private fun requestSecureRetirement(delivery: SecureDelivery) {
        val active = port
        val key = secureDocumentKey
        if (active != null && key != null && delivery.reconnect.authenticates(active, active, key)) {
            requestSecureClear(active, delivery.ticket, delivery)
        } else if (delivery.connected) requestSecureClear(delivery.source, delivery.ticket, delivery)
    }

    private fun documentKey(value: Any?): String? = (value as? String)?.takeIf(SecureRendererTracker::valid)

    private fun bindSecureDocument(key: String): Boolean {
        if (secureDocumentKey != null && secureDocumentKey != key) return false
        secureDocumentKey = key
        return true
    }

    private fun requestSecureClear(source: WebExtension.Port, ticket: Int, delivery: SecureDelivery?) {
        if (delivery != null && secureReceipts.values.any {
                it.delivery === delivery && it.port === source && it.requiresClear
            }) return
        // Keep retirement independent of the ordinary request limit and reply timeout.
        val id = ++sequence
        val options = JSONObject().put("ticket", ticket)
        if (delivery != null) secureReceipts[id] = SecureReceipt(delivery, source, requiresClear = true)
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
        closeReceiverIfDrained()
        delivery.settled.complete(Unit)
    }

    internal fun holdRequest(token: String, target: StepTarget): CompletableFuture<Boolean> {
        val active = port ?: return CompletableFuture.completedFuture(false)
        val display = JSONObject().put("ref", target.ref.ref).put("snapshot", target.ref.snapshotId).put("name", target.name)
        return send(active, "hold-request", JSONObject().put("token", token).put("target", display)
            .put("frame", target.frameReceiver != null)).thenApply { it.optBoolean("data") }
    }

    internal fun crop(view: GeckoView, target: ElementRef, rect: TargetRect, request: RequestApprovalLease? = null): CompletableFuture<Bitmap?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        val coordinates = JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom))
        return crop(active, view, target, coordinates, rect, request) { true }
    }

    /** B66 · The picture on a permission card. [wanted] ends its tries as soon as nobody waits for it. */
    internal fun cardCrop(view: GeckoView, target: ElementRef, rect: TargetRect, wanted: () -> Boolean): CompletableFuture<Bitmap?> {
        val active = port ?: return CompletableFuture.completedFuture(null)
        return crop(active, view, target, JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom)), rect, null, wanted)
    }

    private fun crop(
        active: WebExtension.Port, view: GeckoView, target: ElementRef, coordinates: JSONArray, rect: TargetRect,
        request: RequestApprovalLease?, wanted: () -> Boolean,
    ): CompletableFuture<Bitmap?> {
        val crop = JSONObject().put("ref", target.ref).put("snapshot", target.snapshotId).put("rect", coordinates)
        val options = JSONObject().put("crop", crop).put("requestCrop", request != null)
        return PictureTries.take(PictureTries.EXTRA, { currentView(active, view) && wanted() }, { true }) {
            captureOnce(active, view, options) { mask, bitmap, proof ->
                mask.crop(bitmap, rect)?.let { image ->
                    if (request == null || request.bindPreviewCrop(proof)) image else {
                        image.recycle()
                        null
                    }
                }
            }
        }.thenApply { it.picture }
    }

    private fun currentView(active: WebExtension.Port, view: GeckoView) =
        !closed && port === active && view.session === session && view.isShown

    /** A picture for a read keeps its one try. */
    private fun capture(
        active: WebExtension.Port,
        view: GeckoView,
        options: JSONObject,
        transform: (ScreenshotMask, Bitmap, String) -> Bitmap? = { mask, bitmap, _ -> mask.blur(bitmap) },
    ): CompletableFuture<Bitmap?> = captureOnce(active, view, options, transform).thenApply { it.picture }

    private fun captureOnce(
        active: WebExtension.Port,
        view: GeckoView,
        options: JSONObject,
        transform: (ScreenshotMask, Bitmap, String) -> Bitmap?,
    ): CompletableFuture<PictureTake<Bitmap>> {
        var lost: String? = null
        fun current() = currentView(active, view)
        return send(active, "capture-begin", options).thenCompose { before ->
            val plan = before.optJSONObject("data")
            val mask = plan?.let(ScreenshotMask::parse)
            val id = plan?.optString("id").orEmpty()
            if (mask == null || !id.matches(Regex("[0-9-]{7,43}")) || !current()) {
                val reason = PictureTries.word(before.optString("captureReason"))
                // The page waits for two frames before it answers. Its proof can run out in that time as well.
                if (plan == null && reason == PictureTries.EXPIRED) lost = reason
                Log.w("B48", "capture-begin dropped: plan=${plan != null}, mask=${mask != null}, id=${id.matches(Regex("[0-9-]{7,43}"))}, current=${current()}, reason=$reason")
                return@thenCompose CompletableFuture.completedFuture(null)
            }
            paintedFrame(active, view, mask).thenCompose { bitmap ->
                send(active, "capture-end", JSONObject().put("id", id)).thenApply { after ->
                    if (after.opt("data") == false) lost = PictureTries.word(after.optString("captureReason"))
                    if (bitmap != null && current() && after.optBoolean("data")) {
                        transform(mask, bitmap, id).also { if (it == null) Log.w("B48", "capture transform returned no image") }
                    } else {
                        Log.w("B48", "capture-end dropped: pixels=${bitmap != null}, current=${current()}, proof=${after.optBoolean("data")}, reason=${lost ?: "none"}")
                        null
                    }
                }.whenComplete { _, _ -> bitmap?.recycle() }
            }
        }.exceptionally {
            Log.w("B48", "capture dropped: page-map operation or transform failed")
            null
        }.thenApply { image -> lost?.let { PictureTake.lost(it) } ?: PictureTake.of(image) }
    }

    private fun paintedFrame(active: WebExtension.Port, view: GeckoView, mask: ScreenshotMask): CompletableFuture<Bitmap?> {
        val result = CompletableFuture<Bitmap?>()
        fun capture(attemptsLeft: Int) {
            if (closed || port !== active || view.session !== session || !view.isShown) {
                Log.w("B48", "capture-pixels dropped: session, port or view no longer current")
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
                        else {
                            Log.w("B48", "capture-pixels dropped: no frame or mask paint witness missing")
                            result.complete(null)
                        }
                    }
                }, {
                    Log.w("B48", "capture-pixels dropped: Gecko capture failed")
                    result.complete(null)
                })
            } catch (_: RuntimeException) {
                Log.w("B48", "capture-pixels dropped: capture threw")
                result.complete(null)
            }
        }
        capture(4)
        return result
    }

    private fun trustedSender(sender: WebExtension.MessageSender): Boolean {
        val uri = runCatching { URI(sender.url) }.getOrNull()
        return sender.session === session && sender.webExtension.id == EXTENSION_ID && sender.isTopLevel &&
            sender.environmentType == WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT &&
            uri?.scheme in setOf("https", "http") && uri?.host != null && uri.rawUserInfo == null && allowsDocument(uri)
    }

    override fun onConnect(port: WebExtension.Port) {
        if (receiverClosed || closed && secureDeliveries.isEmpty() || !trustedSender(port.sender)) {
            Log.w("B48", "page-map connection refused: receiver closed or sender untrusted")
            port.disconnect()
            return
        }
        invalidateDocument()
        this.port = port
        port.setDelegate(this)
    }

    override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
        if (nativeApp != NATIVE_APP || receiverClosed || !trustedSender(sender)) return null
        val receipt = decodeGeckoPortMessage(message) ?: return null
        if (receipt.optString("event") != "secure-document-retired") return null
        val key = documentKey(receipt.opt("secureDocument")) ?: return null
        val ticket = receipt.opt("ticket") as? Int ?: return null
        // The hiding sandbox can acknowledge its own exact ticket independently
        // of a disconnected port or a successor's same URL in the same renderer.
        val retired = secureDeliveries.filter { it.ticket == ticket && it.reconnect.identifiesDocument(key) }
        if (retired.isEmpty()) return null
        retired.forEach(::settleSecureDelivery)
        return GeckoResult.fromValue<Any>(true)
    }

    internal fun onEditorInvalidated(ticket: Int, callback: () -> Unit): AutoCloseable {
        editorInvalidations[ticket] = callback
        return AutoCloseable { if (editorInvalidations[ticket] === callback) editorInvalidations.remove(ticket) }
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val reply = decodeGeckoPortMessage(message) ?: return
        if (reply.optString("event") == "secure-document") {
            val key = documentKey(reply.opt("secureDocument")) ?: return
            if (port !== this.port || !bindSecureDocument(key)) return
            for (delivery in secureDeliveries.toList()) {
                if (delivery.reconnect.authenticates(this.port, port, key)) {
                    requestSecureClear(port, delivery.ticket, delivery)
                }
            }
            return
        }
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
        if (receipt != null && receipt.port === port && reply.opt("ok") is Boolean) {
            secureReceipts.remove(id)
            // An original send or an authenticated recovery clear can settle the edit
            // even after its URI changed. Only the original send can report success.
            if (!receipt.requiresClear || reply.opt("ok") == true && reply.opt("data") == true) {
                settleSecureDelivery(receipt.delivery)
            }
        }
        if (closed || port !== this.port) return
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
        else {
            Log.w("B48", "page-map reply refused: documentMatches=$matchesDocument, ok=${reply.optBoolean("ok")}")
            request.result.completeExceptionally(IllegalStateException("Page map request refused"))
        }
    }

    override fun onDisconnect(port: WebExtension.Port) {
        secureReceipts.values.removeAll { it.port === port }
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
        if (secureDeliveries.isEmpty()) invalidateDocument() else {
            // Keep the trusted receiver alive while closing, so Stop can retire an
            // already-admitted edit even when its original port has disconnected.
            detach(keepRecoveryPort = true)
            secureDeliveries.toList().forEach(::requestSecureRetirement)
        }
        closeReceiverIfDrained()
    }

    internal fun closeAfterSecureDelivery(onDrained: () -> Unit) {
        close()
        CompletableFuture.allOf(*secureDeliveries.map { it.settled }.toTypedArray()).thenRun(onDrained)
    }

    private fun closeReceiverIfDrained() {
        if (!closed || receiverClosed || secureDeliveries.isNotEmpty()) return
        receiverClosed = true
        val previous = port
        port = null
        secureDocumentKey = null
        previous?.requestPeerClose()
        runCatching { session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP) }
    }

    private fun detach(keepRecoveryPort: Boolean = false) {
        releaseSnapshot()
        documentEpoch++
        updateOrigin(null)
        if (!keepRecoveryPort) {
            port = null
            secureDocumentKey = null
        }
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
        beforePost: (() -> Boolean)? = null,
    ): CompletableFuture<JSONObject> {
        if (closed || port !== active || pending.size >= 8) {
            // The local preflight refused the commit before it could reach Gecko.
            delivery?.let(::settleSecureDelivery)
            Log.w("B48", "$operation dropped: closed=$closed, currentPort=${port === active}, pendingLimit=${pending.size >= 8}")
            return failed("Page map unavailable")
        }
        val id = ++sequence
        val future = CompletableFuture<JSONObject>()
        if (delivery != null) {
            // Keep this witness separate from the page request timeout so a late
            // authenticated receipt can still settle an interrupted edit.
            secureReceipts[id] = SecureReceipt(delivery, active, requiresClear = false)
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
            pending.remove(id)?.let {
                Log.w("B48", "$operation dropped: page-map reply timed out")
                it.result.completeExceptionally(IllegalStateException("Page map timed out"))
            }
        }
        pending[id] = Pending(future, deadline)
        handler.postDelayed(deadline, TIMEOUT_MS)
        try {
            if (beforePost != null) check(beforePost() && port === active && !closed && pending.containsKey(id)) {
                "The assignment is no longer authorized"
            }
            active.postMessage(JSONObject().put("request", id).put("operation", operation).put("options", options))
        } catch (error: RuntimeException) {
            handler.removeCallbacks(deadline)
            pending.remove(id)
            Log.w("B48", "$operation dropped: native port post failed")
            future.completeExceptionally(error)
        }
        val delay = proofReplyDelayMillis?.invoke(operation) ?: 0L
        return if (delay <= 0) future else future.thenCompose { reply ->
            CompletableFuture<JSONObject>().also { delayed ->
                handler.postDelayed({ delayed.complete(reply) }, delay)
            }
        }
    }

    private fun <T> failed(reason: String): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(IllegalStateException(reason)) }
}
