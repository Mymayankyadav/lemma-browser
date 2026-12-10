// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewRefusal
import org.lemma.browser.agent.watch.ViewStepResult
import org.lemma.browser.agent.watch.WatchInputState
import java.util.concurrent.CompletableFuture

/** UI-thread cache owned by a single authenticated B34 Gecko port. Invalidation hides old marks immediately. */
internal class CompanionDrawingPage(
    private val allowed: (CompanionTab) -> Boolean,
    private val request: (CompanionTab) -> CompletableFuture<ViewPageGeometry>,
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
        tab != null && tab == bound && allowed(tab) && elapsedMillis() - lastReply < 1_500
    }

    /** Called by the selected host's existing page poll. Reads are coalesced with explicit owner/step reads. */
    fun refresh(tab: CompanionTab, start: Boolean = true, changed: () -> Unit) {
        this.changed = changed
        if (!start && bound != tab) return
        if (current(tab) == null || elapsedMillis() - lastReply >= 250) read(tab)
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
        request(tab).whenComplete { page, failure ->
            if (pending !== result) return@whenComplete
            pending = null
            val next = if (failure == null && version == revision && bound == tab && allowed(tab)) {
                page
            } else null
            val differs = next != geometry
            geometry = next
            lastReply = elapsedMillis()
            result.complete(next)
            if (differs) changed?.invoke()
        }
        return result
    }

    /** Owner input revokes a queued step, even if the owner resumes before the geometry arrives. */
    fun dispatchViewStep(
        tab: CompanionTab,
        currentPermit: () -> WatchInputState.Permit?,
        bindTargets: (() -> CompletableFuture<Boolean>)?,
        apply: () -> CompletableFuture<ViewStepResult>,
    ): CompletableFuture<ViewStepResult> {
        fun refused(reason: ViewRefusal) = CompletableFuture.completedFuture(ViewStepResult(reason))
        val permit = currentPermit() ?: return refused(ViewRefusal.DENIED)
        val document = documentVersion
        fun authorized() = document == documentVersion && currentPermit() === permit
        return read(tab).thenCompose {
            if (!authorized()) return@thenCompose refused(ViewRefusal.DENIED)
            if (bindTargets == null) return@thenCompose apply()
            bindTargets().thenCompose { bound ->
                when {
                    !authorized() -> refused(ViewRefusal.DENIED)
                    !bound -> refused(ViewRefusal.REGION)
                    else -> apply()
                }
            }
        }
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
        bound = null
        invalidate()
        if (!wasAvailable) changed?.invoke()
    }

    fun release() {
        changed = null
        bound = null
        invalidate()
    }

    private fun elapsedMillis() = System.nanoTime() / 1_000_000
}

internal fun decodeDrawingGeometry(raw: JSONObject): ViewPageGeometry {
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
