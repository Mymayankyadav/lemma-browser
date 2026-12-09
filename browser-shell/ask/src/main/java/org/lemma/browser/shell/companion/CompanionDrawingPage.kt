// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import java.util.concurrent.CompletableFuture

/** UI-thread cache owned by a single authenticated B34 Gecko port. Invalidation hides old marks immediately. */
internal class CompanionDrawingPage(
    private val allowed: (CompanionTab) -> Boolean,
    private val request: (CompanionTab) -> CompletableFuture<JSONObject>,
) {
    var documentVersion = 0L
        private set
    private var revision = 0L
    private var bound: CompanionTab? = null
    private var geometry: ViewPageGeometry? = null
    private var pending: CompletableFuture<ViewPageGeometry?>? = null
    private var lastReply = 0L
    private var changed: (() -> Unit)? = null

    fun current(tab: CompanionTab?): ViewPageGeometry? = geometry?.takeIf {
        tab != null && tab == bound && allowed(tab) && SystemClock.uptimeMillis() - lastReply < 1_500
    }

    /** Called by the selected host's existing page poll. Reads are coalesced with explicit owner/step reads. */
    fun refresh(tab: CompanionTab, changed: () -> Unit) {
        this.changed = changed
        if (current(tab) == null || SystemClock.uptimeMillis() - lastReply >= 250) read(tab)
    }

    fun read(tab: CompanionTab): CompletableFuture<ViewPageGeometry?> {
        if (bound != tab) {
            bound = tab
            invalidate()
        }
        if (!allowed(tab)) {
            invalidate()
            return CompletableFuture.completedFuture(null)
        }
        pending?.let { return it }
        val version = revision
        val result = CompletableFuture<ViewPageGeometry?>()
        pending = result
        request(tab).whenComplete { body, failure ->
            if (pending !== result) return@whenComplete
            pending = null
            val next = if (failure == null && version == revision && bound == tab && allowed(tab)) {
                runCatching { decode(body) }.getOrNull()
            } else null
            val differs = next != geometry
            geometry = next
            lastReply = SystemClock.uptimeMillis()
            result.complete(next)
            if (differs) changed?.invoke()
        }
        return result
    }

    fun invalidate() {
        revision++
        val previous = geometry
        geometry = null
        val retired = pending
        pending = null
        retired?.complete(null)
        if (previous != null) changed?.invoke()
    }

    fun retireDocument() {
        val wasAvailable = geometry != null
        documentVersion++
        invalidate()
        if (!wasAvailable) changed?.invoke()
    }

    fun release() {
        changed = null
        bound = null
        invalidate()
    }

    private fun decode(raw: JSONObject): ViewPageGeometry {
        val viewport = box(raw.getJSONArray("viewport"))
        val items = raw.getJSONArray("entries")
        require(items.length() <= 6_000)
        val elements = buildMap {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                val id = item.getString("id")
                require(id.length in 4..131 && id.startsWith("pm:"))
                val secure = item.getBoolean("secure")
                val text = if (secure) "" else item.getString("name")
                require(put(id, ViewPageElement(box(item.getJSONArray("bounds")), text, secure)) == null)
            }
        }
        val regions = raw.getJSONArray("secureRegions")
        require(regions.length() <= 1_024)
        val secure = (0 until regions.length()).map { box(regions.getJSONArray(it)) }
        return ViewPageGeometry(raw.getString("documentId"), viewport, elements, secure,
            layoutId = raw.getString("layoutId"))
    }

    private fun box(coordinates: JSONArray): PageBox {
        require(coordinates.length() == 4)
        return PageBox(coordinates.getDouble(0), coordinates.getDouble(1),
            coordinates.getDouble(2), coordinates.getDouble(3)).also { require(it.valid) }
    }
}
