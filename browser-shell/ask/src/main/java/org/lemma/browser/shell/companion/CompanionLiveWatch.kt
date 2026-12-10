// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.view.View
import android.view.Window
import org.lemma.browser.agent.watch.LiveWatchInput
import org.lemma.browser.agent.watch.SharedWatchTargets
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchInputState
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.shell.marks.B35PageTools
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture

/** Observes owner input for both native modes and mounts BF4 for audited Live effects. */
internal class CompanionLiveWatch(
    private val window: Window,
    private val gecko: GeckoView,
    private val panel: View,
    private val policy: WatchPolicy,
    private val audit: WatchAudit?,
    private val presence: CompanionPresenceState,
    private val current: () -> ViewPageState,
    private val companionMenuOpen: () -> Boolean = { false },
) : AutoCloseable {
    private var generation = 0L
    private var attachmentId: String? = null
    private var closed = false
    private var input: LiveWatchInput? = null
    val permit: WatchInputState.Permit? get() = input?.permit
    var session: WatchSession? = null
        private set

    private class Pending(val drafts: List<CaptureDraft>, val documentVersion: Long)
    private class SentElements(val documentVersion: Long, val names: Map<String, String>)
    private var pending: Pending? = null
    private var sentElements: SentElements? = null
    private var bindingVersion = 0L
    private var shared: SharedWatchTargets? = null
    private var previousPage: ViewPageGeometry? = null
    private var projectedPage: ViewPageGeometry? = null

    private fun observedId(state: ViewPageState) = state.attachmentId.takeIf {
        !closed && !state.privateTab && !state.neverAsk && state.viewAllowed &&
            (state.mode == ViewSessionMode.WATCH || state.mode == ViewSessionMode.LIVE)
    }

    private fun liveId(state: ViewPageState) = observedId(state).takeIf { state.mode == ViewSessionMode.LIVE }

    fun sync() {
        val state = current()
        val id = observedId(state)
        if (id == attachmentId) return
        stop()
        if (id == null || !gecko.isAttachedToWindow) return
        val owner = presence.viewInput ?: return
        val observer = LiveWatchInput.attach(window, gecko, owner, { session?.pause() }, panel, companionMenuOpen)
        input = observer
        attachmentId = id
        if (state.mode != ViewSessionMode.LIVE) return
        val sink = audit ?: return
        val stamp = generation
        val extension = runCatching { WatchSession.extensionForLive(gecko) }.getOrNull() ?: return
        extension.accept({ installed ->
            if (installed != null && generation == stamp && liveId(current()) == id && gecko.isAttachedToWindow) {
                session = runCatching {
                    WatchSession.attachLive(gecko, window, installed, {
                        val state = current()
                        generation == stamp && !state.approvalWaiting && liveId(state) == id
                    }, sink, policy, panel, companionMenuOpen, observer)
                }.getOrNull()
            }
        }, { })
    }

    fun ownerSent(attachment: CompanionAttachment): WatchInputState.Permit? {
        sync()
        if (attachmentId != attachment.marksId || current().approvalWaiting) return null
        return input?.resumeFromOwner()
    }

    /** Only an owner Send can resume BF4 and authorize a new collection of element IDs. */
    fun prepareSend(drafts: List<CaptureDraft>, documentVersion: Long) {
        pending = null
        val state = current()
        if (state.approvalWaiting || liveId(state) == null) return
        sync()
        val watch = session ?: return
        if (watch.hasDocument && watch.resumeFromOwner()) pending = Pending(drafts, documentVersion)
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
            sentElements = SentElements(selected.documentVersion, names)
            bindingVersion++
            shared = null
            previousPage = null
        }
        pending = null
    }

    /** Bind against the visible page. A coherent empty binding lets the executor return its normal refusal. */
    fun bindForStep(tools: B35PageTools, documentVersion: Long): CompletableFuture<Boolean> {
        val version = ++bindingVersion
        shared = null
        previousPage = null
        val sent = sentElements ?: return CompletableFuture.completedFuture(true)
        val state = current()
        val page = state.page ?: return CompletableFuture.completedFuture(true)
        val active = liveId(state) ?: return CompletableFuture.completedFuture(true)
        if (state.sheetOpen || state.approvalWaiting || documentVersion != sent.documentVersion) return CompletableFuture.completedFuture(true)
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
        input?.close()
        input = null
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
