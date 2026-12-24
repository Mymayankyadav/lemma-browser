// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.CompanionMask
import org.lemma.browser.agent.CompanionMaskReason
import org.lemma.browser.agent.CompanionOutline
import org.lemma.browser.agent.CompanionPaintWitness
import org.lemma.browser.agent.CompanionPixels
import org.lemma.browser.agent.CompanionRect
import org.lemma.browser.core.RetiredPageMapPorts
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.math.ceil
import kotlin.math.floor

/** A session-local, read-only port on BF2's packaged extension. */
internal class CompanionGecko(
    val session: GeckoSession,
    private val handler: Handler,
    private val access: CompanionAccess,
    private val io: Executor,
    private val privateTextAllowed: (() -> Boolean)? = null,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate, AutoCloseable {
    private data class Pending(
        val tab: CompanionTab,
        val operation: String,
        val future: CompletableFuture<Any>,
        val timeout: Runnable,
    )
    private var extension: WebExtension? = null
    private var port: WebExtension.Port? = null
    private var nextRequest = 0
    private var closed = false
    private val pending = mutableMapOf<Int, Pending>()
    /** Port identity changes even on a reload at the same address. */
    fun document(): (() -> Boolean)? {
        val owner = port ?: return null
        return { !closed && port === owner && session.isOpen && !session.settings.usePrivateMode }
    }

    val isReady: Boolean get() = !closed && port != null
    val drawingPage = CompanionDrawingPage(
        allowed = { tab -> isReady && access.captureRefusal(tab, session.settings.usePrivateMode) == null },
        request = { tab -> objectReply(tab, "drawing-geometry").thenApply(::decodeDrawingGeometry) },
    )

    init {
        require(!session.settings.usePrivateMode || privateTextAllowed != null)
        extensionFor(session).accept({ installed ->
            if (installed != null && !session.isOpen) {
                RetiredPageMapPorts.drain(session, installed)
            } else if (!closed && installed != null) {
                extension = installed
                session.webExtensionController.setMessageDelegate(installed, this, NATIVE_APP)
            }
        }, { })
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (closed || !session.isOpen || sender.session !== session || sender.webExtension.id != EXTENSION_ID ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT || !sender.isTopLevel ||
            webUri(sender.url.orEmpty()) == null || (session.settings.usePrivateMode && privateTextAllowed == null)
        ) {
            port.disconnect()
            return
        }
        retire(closePeer = true)
        if (closed || !session.isOpen) {
            port.disconnect()
            return
        }
        this.port = port
        port.setDelegate(this)
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (this.port === port) retire()
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (this.port !== port || message !is String) return
        if (session.settings.usePrivateMode && privateTextAllowed?.invoke() != true) return
        if (message.length > MAX_PORT_MESSAGE) {
            // B45: a reply too large to read used to be dropped and then timed out ("Could not prepare this attachment").
            // Fail its own request at once with the reason, so the owner is told this page is too large to share whole.
            val requestKey = Regex("\"request\"\\s*:\\s*(\\d+)")
            val id = (requestKey.find(message.take(512)) ?: requestKey.find(message.takeLast(512)))?.groupValues?.get(1)?.toIntOrNull()
            val active = id?.let(pending::remove) ?: return
            handler.removeCallbacks(active.timeout)
            active.future.completeExceptionally(CaptureRefused(CaptureRefusal.UNAVAILABLE, STAGE_TOO_LARGE))
            return
        }
        val packet = runCatching { JSONObject(message) }.getOrNull() ?: return
        if (packet.optString("event") == "drawing-invalidated") {
            drawingPage.invalidate()
            return
        }
        val active = pending.remove(packet.optInt("request", -1)) ?: return
        handler.removeCallbacks(active.timeout)
        val data = packet.opt("data")
        val proofStage = packet.optString("captureFailure").takeIf {
            (active.operation == "begin" || active.operation == "end") && it in captureFailureStages
        }
        val refusal = refusalFor(active.tab, active.operation)
        if (refusal != null) active.future.completeExceptionally(CaptureRefused(refusal))
        else if (!sameDocument(active.tab.address, packet.optString("address")) || data == null || data === JSONObject.NULL ||
            active.operation == "end" && data == false && proofStage != null) {
            val counters = if (active.operation == "end" && data == false && proofStage == "transaction") {
                paintCounters(packet.optJSONArray("captureCounters"))
            } else emptyList()
            active.future.completeExceptionally(CaptureRefused(CaptureRefusal.UNAVAILABLE, proofStage ?: active.operation, counters))
        }
        else active.future.complete(data)
    }

    private fun refusalFor(tab: CompanionTab, operation: String): CaptureRefusal? {
        if (!session.settings.usePrivateMode) return access.refusal(tab)
        if (privateTextAllowed?.invoke() != true || operation !in setOf("page", "selection")) {
            return CaptureRefusal.PRIVATE
        }
        return access.refusal(tab)
    }

    /** Only the redacted text projection is available to the transient private relay. */
    fun preparePrivateText(tab: CompanionTab, request: CaptureRequest): CompletableFuture<CaptureDraft> {
        if (!session.settings.usePrivateMode || privateTextAllowed?.invoke() != true) return unavailable(CaptureRefusal.PRIVATE)
        if (request !is CaptureRequest.Selection && (request !is CaptureRequest.Page || !request.visibleOnly || request.screenshot)) {
            return unavailable(CaptureRefusal.PRIVATE)
        }
        access.refusal(tab)?.let { return unavailable(it) }
        return prepareAllowed(tab, request, null, GeckoView::capturePixels)
    }

    private fun ask(tab: CompanionTab, operation: String, options: JSONObject = JSONObject()): CompletableFuture<Any> {
        refusalFor(tab, operation)?.let {
            return unavailable(it)
        }
        val active = port ?: return unavailable(stage = STAGE_NOT_READY)
        val address = webUri(tab.address)?.toASCIIString() ?: return unavailable()
        val id = ++nextRequest
        val future = CompletableFuture<Any>()
        val timeout = Runnable {
            pending.remove(id)?.future?.completeExceptionally(CaptureRefused(CaptureRefusal.UNAVAILABLE, STAGE_TIMEOUT))
        }
        pending[id] = Pending(tab, operation, future, timeout)
        handler.postDelayed(timeout, requestTimeoutMs(operation))
        try {
            active.postMessage(JSONObject().put("request", id).put("operation", operation)
                .put("options", options.put("address", address)))
        } catch (failure: RuntimeException) {
            pending.remove(id)
            handler.removeCallbacks(timeout)
            future.completeExceptionally(failure)
        }
        return future
    }

    private fun objectReply(tab: CompanionTab, operation: String, options: JSONObject = JSONObject()) =
        ask(tab, operation, options).thenApply { it as? JSONObject ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE) }

    fun guide(tab: CompanionTab, operation: String, options: JSONObject): CompletableFuture<JSONObject> {
        if (operation !in setOf("guide-map", "guide-locate", "guide-edit", "guide-stop", "guide-proof") ||
            session.settings.usePrivateMode || access.captureRefusal(tab) != null) return unavailable()
        return objectReply(tab, operation, options)
    }

    fun label(tab: CompanionTab): CompletableFuture<PageLabel> =
        objectReply(tab, "label").thenApply(::labels)

    fun picker(tab: CompanionTab, kind: String, source: String? = null): CompletableFuture<PickerMap> {
        access.captureRefusal(tab, session.settings.usePrivateMode)?.let { return unavailable(it) }
        return objectReply(tab, "picker", JSONObject().put("kind", kind).put("source", source)).thenApply { reply ->
            val raw = reply.getJSONArray("entries")
            val entries = (0 until raw.length()).mapNotNull { index ->
                val entry = raw.getJSONObject(index)
                val rect = entry.optJSONArray("rect")?.let(::rect)
                val id = entry.getString("id")
                if (rect == null && kind != "video") null
                else PickerEntry(id, entry.getString("name"), rect ?: CompanionRect(0f, 0f, 1f, 1f))
            }
            PickerMap(reply.getDouble("width").toFloat(), reply.getDouble("height").toFloat(), entries)
        }
    }

    fun reveal(tab: CompanionTab, id: String): CompletableFuture<PickerMap> =
        objectReply(tab, "reveal", JSONObject().put("id", id)).thenApply { reply ->
            PickerMap(reply.getDouble("width").toFloat(), reply.getDouble("height").toFloat(),
                listOf(PickerEntry(id, "", rect(reply.getJSONArray("rect")))))
        }

    @JvmOverloads
    fun prepare(
        tab: CompanionTab,
        request: CaptureRequest,
        view: GeckoView?,
        capturePixels: (GeckoView) -> GeckoResult<Bitmap> = GeckoView::capturePixels,
    ): CompletableFuture<CaptureDraft> = access.captureRefusal(tab, session.settings.usePrivateMode)?.let { unavailable(it) }
        ?: prepareAllowed(tab, request, view, capturePixels)

    private fun prepareAllowed(
        tab: CompanionTab, request: CaptureRequest, view: GeckoView?, capturePixels: (GeckoView) -> GeckoResult<Bitmap>,
    ): CompletableFuture<CaptureDraft> = when (request) {
        is CaptureRequest.Selection -> objectReply(tab, "selection", JSONObject()
            .put("text", request.raw?.limitCharacters(SELECTION_LIMIT + 1))).thenApply { reply ->
            // B45: an empty selection is "nothing selected", not a chip with no text.
            val picked = reply.getString("text").takeIf { it.isNotBlank() }
                ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE, "selection")
            val text = selectionText(picked)
            val heading = reply.optString("heading").takeIf(String::isNotBlank)?.let {
                CompanionOutline.render(listOf(CompanionOutline.Node.Element("p", listOf(CompanionOutline.Node.Text(it)))))
            }
            draft(tab, CaptureKind.SELECTION, reply, text.text).copy(outline = heading,
                selectionCut = text.cut || reply.optBoolean("cut") ||
                    (request.raw?.let { it.codePointCount(0, it.length) } ?: 0) > SELECTION_LIMIT)
        }
        is CaptureRequest.Page -> objectReply(tab, "page", JSONObject().put("visible", request.visibleOnly))
            .thenCompose { reply ->
                val entries = reply.getJSONArray("entries")
                val bounded = JSONArray()
                val ids = mutableListOf<String>()
                val names = mutableMapOf<String, String>()
                var budget = SELECTION_LIMIT - 52
                for (index in 0 until entries.length()) {
                    val item = entries.getJSONObject(index)
                    val serial = item.toString()
                    val size = serial.codePointCount(0, serial.length) + 1
                    if (size > budget) break
                    bounded.put(item)
                    (item.opt("id") as? String)?.let { id ->
                        ids.add(id)
                        names[id] = item.optString("name")
                    }
                    budget -= size
                }
                val text = if (request.visibleOnly) {
                    (0 until bounded.length()).map { bounded.getJSONObject(it).getString("name") }
                        .filter(String::isNotBlank).joinToString("\n")
                } else JSONObject().put("untrusted", true).put("elements", bounded)
                    .put("truncated", reply.optBoolean("truncated") || bounded.length() < entries.length()).toString()
                val draft = draft(tab, CaptureKind.PAGE, reply, text).copy(elementIds = ids, elementNames = names)
                if (request.screenshot) pixels(tab, view, JSONObject(), capturePixels).thenApply { draft.copy(jpeg = it) }
                else CompletableFuture.completedFuture(draft)
            }
        is CaptureRequest.Area -> {
            val area = request.area
            val options = JSONObject().put("area", JSONArray(listOf(area.left, area.top, area.right, area.bottom)))
            objectReply(tab, "label").thenCompose { label ->
                picker(tab, "element").thenCompose { map ->
                    val ids = map.entries.filter { entry ->
                        val box = entry.rect
                        box.left < area.right * map.width && box.right > area.left * map.width &&
                            box.top < area.bottom * map.height && box.bottom > area.top * map.height
                    }.map(PickerEntry::id)
                    pixels(tab, view, options, capturePixels).thenApply {
                        draft(tab, CaptureKind.AREA, label).copy(jpeg = it, elementIds = ids)
                    }
                }
            }
        }
        is CaptureRequest.Element -> target(tab, request.id, CaptureKind.ELEMENT, null, view, capturePixels)
        is CaptureRequest.Image -> target(tab, request.id, CaptureKind.IMAGE, "image", view, capturePixels)
        is CaptureRequest.Video -> target(tab, request.id, CaptureKind.VIDEO_MOMENT, "video", view, capturePixels)
    }

    private fun target(tab: CompanionTab, id: String, kind: CaptureKind, mode: String?, view: GeckoView?,
                       capturePixels: (GeckoView) -> GeckoResult<Bitmap>) =
        objectReply(tab, "target", JSONObject().put("id", id).put("media", mode)).thenCompose { reply ->
            val tree = reply.opt("outline")?.let(::outline)
            val video = reply.optJSONObject("video")?.let { data ->
                val captions = data.getJSONArray("captions")
                CaptureVideo(data.getInt("time_s"), data.optInt("duration_s", -1).takeIf { it >= 0 },
                    (0 until captions.length()).map { index ->
                        val cue = captions.getJSONObject(index)
                        CaptureVideo.Caption(cue.getInt("t"), cue.getString("text"))
                    })
            }
            val draft = draft(tab, kind, reply, reply.optString("text").takeIf(String::isNotBlank))
                .copy(outline = tree?.let { CompanionOutline.render(listOf(it)) }, elementIds = listOf(id), video = video)
            if (reply.optBoolean("audio")) CompletableFuture.completedFuture(draft)
            else pixels(tab, view, JSONObject().put("id", id).put("media", mode), capturePixels).thenApply { draft.copy(jpeg = it) }
        }

    data class DrawingFrame(val label: PageLabel, val jpeg: CompanionJpeg, val masks: List<CompanionMask>)

    /** Local drawing retains all proved masks, including covers without an OS-L46 wire reason. */
    fun drawingFrame(tab: CompanionTab, view: GeckoView): CompletableFuture<DrawingFrame> {
        access.captureRefusal(tab, session.settings.usePrivateMode)?.let { return unavailable(it) }
        return label(tab).thenCompose { source ->
            var masks = emptyList<CompanionMask>()
            pixels(tab, view, JSONObject(), GeckoView::capturePixels, drawingMasks = { masks = it }).thenApply { jpeg ->
                DrawingFrame(source, jpeg, masks)
            }
        }
    }

    private fun pixels(tab: CompanionTab, view: GeckoView?, options: JSONObject,
        capturePixels: (GeckoView) -> GeckoResult<Bitmap>,
        drawingMasks: ((List<CompanionMask>) -> Unit)? = null) =
        verifiedPixels(tab, view, options, capturePixels) { verifiedFrame, width, height, crop, allMasks, _ ->
            val jpeg = CompanionPixels.page(verifiedFrame, width, height, crop, allMasks)
                ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
            // Drawing always freezes the whole viewport. Keep origin-free, bounded image coordinates
            // for overpainting ink; these come from the same plan that verified this frame.
            drawingMasks?.invoke(allMasks.map { mask ->
                val r = mask.rect
                CompanionMask(CompanionRect(
                    floor(r.left * jpeg.width / width).coerceIn(0f, jpeg.width.toFloat()),
                    floor(r.top * jpeg.height / height).coerceIn(0f, jpeg.height.toFloat()),
                    ceil(r.right * jpeg.width / width).coerceIn(0f, jpeg.width.toFloat()),
                    ceil(r.bottom * jpeg.height / height).coerceIn(0f, jpeg.height.toFloat()),
                ), mask.reason)
            })
            jpeg
        }

    /** This port never exports a raw bitmap. The owner receives only a proved copy
     * with every opaque region and all four witnesses painted over again. */
    internal fun picture(tab: CompanionTab, view: GeckoView, numbers: Boolean): CompletableFuture<PictureFrame> {
        access.captureRefusal(tab, session.settings.usePrivateMode)?.let { return unavailable(it) }
        return verifiedPixels(tab, view, JSONObject().put("coverNumbers", numbers), GeckoView::capturePixels) {
                source, width, height, _, masks, plan ->
            val places = plan.optJSONArray("places")
            val data = plan.getJSONObject("view")
            val top = data.getDouble("pageTop")
            val points = List(places?.length() ?: 0) { checkNotNull(places).getDouble(it) }
            val image = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
            val canvas = android.graphics.Canvas(image)
            val block = android.graphics.Paint().apply { color = Color.BLACK }
            val sx = source.width / width
            val sy = source.height / height
            for (mask in masks) {
                val r = mask.rect
                canvas.drawRect(floor(r.left * sx) - 1, floor(r.top * sy) - 1,
                    ceil(r.right * sx) + 1, ceil(r.bottom * sy) + 1, block)
            }
            PictureFrame(image, top, data.getDouble("height"), points)
        }
    }

    private fun <T> verifiedPixels(tab: CompanionTab, view: GeckoView?, options: JSONObject,
        capturePixels: (GeckoView) -> GeckoResult<Bitmap>,
        encode: (Bitmap, Float, Float, CompanionRect?, List<CompanionMask>, JSONObject) -> T): CompletableFuture<T> =
        objectReply(tab, "begin", options).thenCompose { plan ->
            val boundPort = port
            // An older port may understand credentials but not the owner's extra text masks.
            // Refuse before readback if it cannot confirm that scan.
            if (options.opt("coverNumbers") == true && plan.optJSONArray("places") == null) {
                throw CaptureRefused(CaptureRefusal.UNAVAILABLE, "plan")
            }
            val viewports = plan.getJSONObject("view")
            val width = viewports.getDouble("width").toFloat()
            val height = viewports.getDouble("height").toFloat()
            val crop = plan.optJSONArray("clip")?.let(::rect)
            val rectangles = plan.getJSONArray("rectangles")
            val reasons = plan.getJSONArray("reasons")
            require(rectangles.length() == reasons.length())
            val masks = (0 until rectangles.length()).map { index ->
                CompanionMask(rect(rectangles.getJSONArray(index)), CompanionMaskReason.entries.firstOrNull {
                    it.wire == reasons.optString(index)
                })
            }
            val painted = plan.getJSONArray("opaque")
            val covers = (0 until painted.length()).map { CompanionMask(rect(painted.getJSONArray(it))) }
            val rawWitnesses = plan.getJSONArray("witnesses")
            val witnesses = (0 until rawWitnesses.length()).map { index ->
                val entry = rawWitnesses.getJSONArray(index)
                val bounds = JSONArray((0..3).map(entry::getDouble))
                CompanionPaintWitness(rect(bounds), Color.parseColor(entry.getString(4)))
            }
            witnessedPixels(view, capturePixels) { frame ->
                CompanionPixels.hasWitnesses(frame, width, height, witnesses)
            }.handle { frame, failure -> frame to failure }.thenCompose { (frame, captureFailure) ->
                val proof = JSONObject().put("proof", plan.getString("proof"))
                ask(tab, "end", proof).handle { verified, failed ->
                    if (frame == null) {
                        throw CaptureRefused(CaptureRefusal.UNAVAILABLE).apply { initCause(captureFailure) }
                    }
                    if (failed != null || verified != true || port !== boundPort ||
                        view == null || view.session !== session || !view.isShown
                    ) {
                        frame.recycle()
                        throw CaptureRefused(CaptureRefusal.UNAVAILABLE, "end").apply { initCause(failed) }
                    }
                    frame
                }.thenApplyAsync({ verifiedFrame ->
                    try {
                        // The bitmap was detached at readback. Check every mask on that same
                        // bitmap without holding Gecko's transaction open for the pixel scan.
                        val covered = runCatching { CompanionPixels.isCovered(verifiedFrame, width, height, masks, witnesses) }
                        if (!covered.getOrDefault(false)) {
                            throw CaptureRefused(CaptureRefusal.UNAVAILABLE, "mask-coverage")
                        }
                        val allMasks = covers + masks + witnesses.map { CompanionMask(it.rect) }
                        encode(verifiedFrame, width, height, crop, allMasks, plan)
                    } finally {
                        verifiedFrame.recycle()
                    }
                }, io)
            }
        }

    private fun witnessedPixels(view: GeckoView?, capturePixels: (GeckoView) -> GeckoResult<Bitmap>,
                                witnessed: (Bitmap) -> Boolean): CompletableFuture<Bitmap> {
        val result = CompletableFuture<Bitmap>()
        fun request(remaining: Int) {
            rawPixels(view, capturePixels).whenComplete { bitmap, failure ->
                if (failure != null) result.completeExceptionally(failure)
                else if (runCatching { witnessed(bitmap) }.getOrDefault(false)) result.complete(bitmap)
                else {
                    bitmap.recycle()
                    if (remaining > 1 && !closed) handler.postDelayed({ request(remaining - 1) }, 32)
                    else result.completeExceptionally(CaptureRefused(CaptureRefusal.UNAVAILABLE))
                }
            }
        }
        request(4)
        return result
    }

    private fun rawPixels(view: GeckoView?, capturePixels: (GeckoView) -> GeckoResult<Bitmap>): CompletableFuture<Bitmap> {
        if (view == null || view.session !== session || !view.isShown) return unavailable()
        val future = CompletableFuture<Bitmap>()
        try {
            capturePixels(view).accept({ bitmap ->
                if (bitmap == null) future.completeExceptionally(CaptureRefused(CaptureRefusal.UNAVAILABLE))
                else future.complete(bitmap)
            }, { error -> future.completeExceptionally(error ?: CaptureRefused(CaptureRefusal.UNAVAILABLE)) })
        } catch (failure: RuntimeException) {
            future.completeExceptionally(failure)
        }
        return future
    }

    /** Discard all private requests immediately, retaining only the local document's empty port.
     * Gecko's bounded reconnect loop must not be exhausted by a long lock/background interval. */
    fun suspendPrivateText() {
        if (session.settings.usePrivateMode) discardPending()
    }

    private fun retire(closePeer: Boolean = false) {
        val previous = port
        port = null
        if (closePeer && previous != null) runCatching { previous.postMessage(JSONObject().put("type", "close-port")) }
        discardPending()
    }

    private fun discardPending() {
        drawingPage.retireDocument()
        val retired = pending.values.toList()
        pending.clear()
        for (request in retired) {
            handler.removeCallbacks(request.timeout)
            request.future.completeExceptionally(CaptureRefused(CaptureRefusal.UNAVAILABLE))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        retire(closePeer = true)
        extension?.let { installed ->
            val controller = session.webExtensionController
            if (controller.getMessageDelegate(installed, NATIVE_APP) === this) {
                controller.setMessageDelegate(installed, null, NATIVE_APP)
            }
            RetiredPageMapPorts.drain(session, installed)
        }
        extension = null
    }

    companion object {
        private fun paintCounters(raw: JSONArray?): List<Long> {
            if (raw == null || raw.length() != 10) return emptyList()
            return (0 until raw.length()).map { index ->
                val value = raw.opt(index)
                if (value !is Int && value !is Long) return emptyList()
                (value as Number).toLong().takeIf { it in 0L..9_007_199_254_740_991L } ?: return emptyList()
            }
        }

        private val captureFailureStages = setOf("document", "classifier", "cover-unavailable", "plan", "viewport",
            "node-limit", "cover-insert", "event", "layout", "mutated", "timeout", "paint-pending", "seal", "transaction", "retired", "capture-error")
        private const val EXTENSION_ID = "page-map@lemma.invalid"
        private const val NATIVE_APP = "lemma.companion"
        private val extensions = WeakHashMap<GeckoRuntime, GeckoResult<WebExtension>>()

        private fun extensionFor(session: GeckoSession): GeckoResult<WebExtension> = try {
            // The B30 menu bridge uses this same Gecko 145 accessor to retain the existing profile.
            val accessor = GeckoSession::class.java.getDeclaredMethod("getRuntime").apply { isAccessible = true }
            val runtime = accessor.invoke(session) as GeckoRuntime
            extensions.getOrPut(runtime) {
                val controller = runtime.webExtensionController
                val installed = controller.ensureBuiltIn("resource://android/assets/lemma-page-map/", EXTENSION_ID)
                if (!session.settings.usePrivateMode) installed else installed.then { extension ->
                    if (extension == null) GeckoResult.fromException(IllegalStateException("Page map unavailable"))
                    else if (extension.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(extension)
                    else controller.setAllowedInPrivateBrowsing(extension, true)
                }
            }
        } catch (failure: Exception) {
            GeckoResult.fromException(failure)
        }

        private fun sameDocument(expected: String, actual: String): Boolean =
            webUri(expected) != null && webUri(expected) == webUri(actual)

        private fun labels(reply: JSONObject) = PageLabel(reply.opt("url") as? String ?: "", reply.optString("title"))

        private fun draft(tab: CompanionTab, kind: CaptureKind, reply: JSONObject, text: String? = null): CaptureDraft {
            val label = labels(reply)
            return CaptureDraft(tab, kind, label.url, label.title, text?.limitCharacters(SELECTION_LIMIT))
        }

        private fun rect(array: JSONArray): CompanionRect {
            require(array.length() == 4)
            return CompanionRect(array.getDouble(0).toFloat(), array.getDouble(1).toFloat(),
                array.getDouble(2).toFloat(), array.getDouble(3).toFloat()).also { require(it.valid()) }
        }

        private fun outline(value: Any): CompanionOutline.Node? = when (value) {
            is String -> CompanionOutline.Node.Text(value)
            is JSONObject -> {
                val children = value.optJSONArray("children")
                val nodes = children?.let { array -> (0 until array.length()).mapNotNull { outline(array.get(it)) } }.orEmpty()
                CompanionOutline.Node.Element(value.getString("tag"), nodes, value.opt("href") as? String, value.opt("alt") as? String)
            }
            else -> null
        }

        private fun <T> unavailable(reason: CaptureRefusal = CaptureRefusal.UNAVAILABLE, stage: String? = null): CompletableFuture<T> =
            CompletableFuture<T>().apply { completeExceptionally(CaptureRefused(reason, stage)) }
    }
}
