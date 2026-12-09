// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.view.View
import android.view.Window
import org.lemma.browser.agent.watch.SharedWatchTargets
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.shell.marks.B35PageTools
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture

/** Owns BF4 for one selected personal GeckoView. Only an owner Send can share result bindings. */
internal class CompanionLiveWatch(
    private val window: Window,
    private val gecko: GeckoView,
    private val panel: View,
    private val policy: WatchPolicy,
    private val audit: WatchAudit,
    private val current: () -> ViewPageState,
    private val companionMenuOpen: () -> Boolean = { false },
) : AutoCloseable {
    private var generation = 0L
    private var attachmentId: String? = null
    private var closed = false
    var session: WatchSession? = null
        private set

    private class Pending(val drafts: List<CaptureDraft>, val document: String)
    private class SentElements(val document: String, val names: Map<String, String>)
    private var pending: Pending? = null
    private var sentElements: SentElements? = null
    private var bindingVersion = 0L
    private var shared: SharedWatchTargets? = null
    private var previousPage: ViewPageGeometry? = null
    private var projectedPage: ViewPageGeometry? = null

    private fun liveId(state: ViewPageState) = state.attachmentId.takeIf {
        !closed && !state.privateTab && !state.neverAsk && state.viewAllowed && state.mode == ViewSessionMode.LIVE
    }

    fun sync() {
        val id = liveId(current())
        if (id == attachmentId) return
        stop()
        if (id == null || !gecko.isAttachedToWindow) return
        attachmentId = id
        val stamp = generation
        val extension = runCatching { WatchSession.extensionForLive(gecko) }.getOrNull() ?: return
        extension.accept({ installed ->
            if (installed != null && generation == stamp && liveId(current()) == id && gecko.isAttachedToWindow) {
                session = runCatching {
                    WatchSession.attachLive(gecko, window, installed, {
                        val state = current()
                        generation == stamp && !state.approvalWaiting && liveId(state) == id
                    }, audit, policy, panel, companionMenuOpen)
                }.getOrNull()
            }
        }, { })
    }

    /** Only an owner Send can resume BF4 and authorize a new collection of element IDs. */
    fun prepareSend(drafts: List<CaptureDraft>) {
        pending = null
        val state = current()
        val page = state.page ?: return
        if (state.approvalWaiting || liveId(state) == null) return
        sync()
        val watch = session ?: return
        if (watch.hasDocument && watch.resumeFromOwner()) pending = Pending(drafts, page.documentId)
    }

    fun shared(sent: List<SentCapture>) {
        val selected = pending ?: return
        val committed = sent.filter { it.draft in selected.drafts }
        if (committed.map { it.draft } == selected.drafts) {
            val names = buildMap {
                for (capture in committed) for (id in capture.elementIds) {
                    capture.draft.elementNames[id]?.takeIf(String::isNotBlank)?.let { put(id, it) }
                }
            }
            sentElements = SentElements(selected.document, names)
            bindingVersion++
            shared = null
            previousPage = null
        }
        pending = null
    }

    /** Bind against the visible page. A coherent empty binding lets the executor return its normal refusal. */
    fun bindForStep(tools: B35PageTools): CompletableFuture<Boolean> {
        val version = ++bindingVersion
        shared = null
        previousPage = null
        val sent = sentElements ?: return CompletableFuture.completedFuture(true)
        val state = current()
        val page = state.page ?: return CompletableFuture.completedFuture(true)
        val active = liveId(state) ?: return CompletableFuture.completedFuture(true)
        if (state.sheetOpen || state.approvalWaiting || page.documentId != sent.document) return CompletableFuture.completedFuture(true)
        if (sent.names.isEmpty()) return CompletableFuture.completedFuture(true)
        return tools.readLiveWatchTargets().handle { cards, failure ->
            if (failure != null || cards == null || version != bindingVersion || sentElements !== sent ||
                active != liveId(current())) return@handle false
            shared = SharedWatchTargets.bind(page, sent.names, cards.values)
            previousPage = null
            true
        }
    }

    fun includeTargets(page: ViewPageGeometry, attachment: String?): ViewPageGeometry {
        val targets = shared ?: return page
        if (attachment == null || attachment != attachmentId) return page
        if (previousPage !== page) {
            projectedPage = targets.onPage(page)
            previousPage = page
        }
        return projectedPage ?: page
    }

    fun stop() {
        generation++
        attachmentId = null
        session?.close()
        session = null
        sentElements = null
        bindingVersion++
        shared = null
        pending = null
        previousPage = null
        projectedPage = null
    }

    override fun close() {
        closed = true
        stop()
    }
}
