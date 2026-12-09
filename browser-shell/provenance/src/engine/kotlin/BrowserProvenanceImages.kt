// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.net.URI
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.lemma.browser.lookups.ImagePageMap
import org.lemma.browser.lookups.LocalProvenanceImage
import org.lemma.browser.lookups.ProvenancePageReview
import org.lemma.browser.lookups.ProvenanceRun
import org.lemma.browser.lookups.PublicImageUrl
import org.lemma.browser.lookups.allowsImageProvenancePage
import org.lemma.browser.lookups.provenanceReviewElements
import org.mozilla.geckoview.WebExtension

data class SelectedProvenanceImage(
    val pageMap: ImagePageMap?,
    val publicImage: PublicImageUrl?,
    val localImage: LocalProvenanceImage,
)

/** Reads only the retained B30 owner gesture, in its originating image document. */
class BrowserProvenanceImages(context: Context) {
    init {
        BrowserRuntime.requireUiThread()
        BrowserRuntime.engine(context, BrowserProfile.Personal).webExtensionController
            .ensureBuiltIn("resource://android/res/raw/", ProvenanceImageInbox.EXTENSION)
            .accept({ it?.let(ProvenanceImageInbox::install) }, {})
    }

    fun read(
        token: String?,
        page: String?,
        image: String?,
        isCurrent: () -> Boolean,
    ): CompletableFuture<SelectedProvenanceImage?> {
        BrowserRuntime.requireUiThread()
        if (token == null || !allowsImageProvenancePage(page) || !isCurrent()) return CompletableFuture.completedFuture(null)
        val result = CompletableFuture<SelectedProvenanceImage?>()
        val map = ProvenanceImageInbox.message(token, "provenance-context")
        result.whenComplete { _, _ -> if (result.isCancelled) map.cancel(false) }
        map.whenComplete { value, _ ->
            val fields = value?.optJSONObject("map")
            val frame = fields?.string("page")?.takeIf(::allowsImageProvenancePage)?.let(URI::create)
            val currentSource = value?.string("image")
            if (result.isDone || !isCurrent() || frame == null || fields == null ||
                image != null && image != currentSource) {
                result.complete(null)
            } else {
                val mapped = fields.takeUnless { ProvenancePageReview.quarantined(frame,
                    it.optJSONArray("review").provenanceReviewElements()) }?.pageMap()
                val local = LocalProvenanceImage {
                    if (isCurrent()) ProvenanceImageInbox.raster(token) else CompletableFuture.completedFuture(null)
                }
                if (!PublicImageUrl.canVerify(currentSource)) result.complete(SelectedProvenanceImage(mapped, null, local))
                else {
                    val proof = ProvenanceImageInbox.message(token, "provenance-image-proof")
                    result.whenComplete { _, _ -> if (result.isCancelled) proof.cancel(false) }
                    proof.whenComplete { response, _ ->
                        if (!isCurrent()) result.complete(null)
                        else result.complete(SelectedProvenanceImage(mapped,
                            PublicImageUrl.verify(currentSource) { response?.optBoolean("publicImage") == true }, local))
                    }
                }
            }
        }
        return result
    }
}

private fun JSONObject.string(name: String) = (opt(name) as? String)?.takeIf(String::isNotBlank)

private fun JSONObject.pageMap(): ImagePageMap {
    val graph = optJSONObject("openGraph")
    val metadata = listOf("og:title", "og:description", "og:site_name", "og:type")
        .mapNotNull { key -> graph?.string(key)?.let { key to it } }.toMap()
    return ImagePageMap(string("page"), string("title"), string("alt"), string("caption"), string("figure"),
        string("paragraph"), string("author"), string("date"), metadata)
}

private object ProvenanceImageInbox : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    const val EXTENSION = "owner-menu@lemma.invalid"
    private const val NATIVE_APP = "lemma.provenance"
    private const val MAX_BASE64 = 1_333_336
    private val main = Handler(Looper.getMainLooper())
    private val pending = mutableMapOf<Int, (JSONObject) -> Unit>()
    private var bridge: WebExtension.Port? = null
    private var sequence = 0

    fun install(extension: WebExtension) {
        if (extension.id == EXTENSION) extension.setMessageDelegate(this, NATIVE_APP)
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (sender.session != null || sender.webExtension.id != EXTENSION ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION) {
            port.disconnect()
            return
        }
        bridge?.disconnect()
        bridge = port
        port.setDelegate(this)
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (port !== bridge || message !is String || message.length > 96_000) return
        val payload = runCatching { JSONObject(message) }.getOrNull() ?: return
        pending[payload.optInt("request")]?.invoke(payload)
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (port !== bridge) return
        bridge = null
        pending.values.toList().forEach { it(JSONObject()) }
    }

    fun message(token: String, operation: String): CompletableFuture<JSONObject?> {
        val result = CompletableFuture<JSONObject?>()
        return request(token, operation, result) { _, data ->
            result.complete(data.takeIf { it.optBoolean("ok") })
        }
    }

    fun raster(token: String): CompletableFuture<ByteArray?> {
        val result = CompletableFuture<ByteArray?>()
        val base64 = StringBuilder()
        var started = false
        return request(token, "provenance-pixels", result) { id, data ->
            when (data.string("phase")) {
                "start" -> {
                    if (started || data.string("mime") != "image/jpeg") result.complete(null)
                    else started = true
                }
                "chunk" -> {
                    val chunk = data.string("data")
                    if (!started || chunk == null || chunk.length > 65_536 || base64.length + chunk.length > MAX_BASE64) {
                        result.complete(null)
                    } else {
                        base64.append(chunk)
                        if (!send(token, "resource-ack", id)) result.complete(null)
                    }
                }
                "end" -> result.complete(if (started && data.optBoolean("ok")) {
                    runCatching { Base64.decode(base64.toString(), Base64.NO_WRAP) }.getOrNull()
                        ?.takeIf { it.size <= ProvenanceRun.MAX_JPEG_BYTES }
                } else null)
                else -> result.complete(null)
            }
        }.also { it.whenComplete { _, _ -> base64.clear() } }
    }

    private fun <T> request(
        token: String, operation: String, result: CompletableFuture<T?>, reply: (Int, JSONObject) -> Unit,
    ): CompletableFuture<T?> {
        BrowserRuntime.requireUiThread()
        if (pending.size >= 4 || !TOKEN.matches(token) || bridge == null) return result.apply { complete(null) }
        // B30's ordinary owner menu uses positive request IDs on the same actor.
        val id = --sequence
        val timeout = Runnable { result.complete(null) }
        pending[id] = { data -> if (!result.isDone) reply(id, data) }
        result.whenComplete { _, _ -> main.post {
            pending.remove(id)
            main.removeCallbacks(timeout)
            if (operation != "provenance-context") send(token, "resource-cancel", id)
        } }
        if (send(token, operation, id)) main.postDelayed(timeout, 12_000L) else result.complete(null)
        return result
    }

    private fun send(token: String, operation: String, request: Int): Boolean {
        val port = bridge ?: return false
        return runCatching {
            port.postMessage(JSONObject().put("token", token).put("operation", operation).put("request", request))
        }.isSuccess
    }

    private val TOKEN = Regex("""\{[0-9a-fA-F-]{36}\}""")
}
