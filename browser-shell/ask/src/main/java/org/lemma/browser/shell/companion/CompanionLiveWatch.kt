// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.view.View
import android.view.Window
import org.lemma.browser.agent.watch.SharedWatchTargets
import org.lemma.browser.agent.watch.ViewPageElement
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

    private class Pending(val drafts: List<CaptureDraft>, val page: ViewPageGeometry, val cards: Collection<ViewPageElement>)
    private var pending: Pending? = null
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

    /** Read locally after Send. Retrying the owner message reuses B34's original signed payload. */
    fun prepareSend(
        drafts: List<CaptureDraft>,
        tools: B35PageTools,
    ): CompletableFuture<Unit> {
        val state = current()
        val page = state.page
        if (page == null || state.approvalWaiting || liveId(state) == null) {
            return CompletableFuture.completedFuture(Unit)
        }
        sync()
        // Opening the underlying Watch actor must never hold up a Companion Send.
        val watch = session ?: return CompletableFuture.completedFuture(Unit)
        if (!watch.hasDocument || !watch.resumeFromOwner()) return CompletableFuture.completedFuture(Unit)
        // Reading BF4 replaces its previous snapshot. Revoke it before accepting another step.
        shared = null
        pending = null
        previousPage = null
        return tools.readLiveWatchTargets().handle { targets, failure ->
            if (session === watch && state.attachmentId == liveId(current()) && failure == null && targets != null) {
                pending = Pending(drafts, page, targets.values)
            }
            Unit
        }
    }

    fun shared(sent: List<SentCapture>) {
        val selected = pending ?: return
        val committed = sent.filter { it.draft in selected.drafts }
        if (committed.map { it.draft } == selected.drafts) {
            val ids = committed.flatMapTo(mutableSetOf()) { it.elementIds }
            shared = SharedWatchTargets.bind(selected.page, ids, selected.cards)
            previousPage = null
        }
        pending = null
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
