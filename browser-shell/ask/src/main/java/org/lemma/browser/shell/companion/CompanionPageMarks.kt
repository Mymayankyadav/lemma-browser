// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.graphics.Point
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONObject
import org.lemma.browser.agent.watch.FrozenCapture
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.ViewStepResult
import org.lemma.browser.agent.watch.WatchInputState
import org.lemma.browser.shell.R
import org.lemma.browser.shell.marks.B35PageTools
import org.lemma.browser.shell.marks.RedactedDrawingFrame
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture

/** Owns drawing, geometry and shared capture IDs for precisely one mounted personal page. UI thread only. */
internal class CompanionPageMarks(
    activity: Activity,
    val tab: CompanionTab,
    val gecko: GeckoView,
    private val viewport: FrameLayout,
    rail: ViewGroup,
    panel: View,
    host: CompanionHost,
    presence: CompanionPresenceState,
    private val bridge: CompanionGecko,
    private val authority: () -> ViewPageState,
    private val stage: (DrawingAttachment) -> Unit,
    onDrawingClosed: () -> Unit,
    private val onDocumentChanged: () -> Unit,
) : CompanionDrawingHost, AutoCloseable {
    private val projection = bridge.drawingPage
    private var document = projection.documentVersion
    private var hadDocument = bridge.isReady
    private var documentId: String? = null
    private var closed = false
    private var captureAttachment: String? = null
    private val captures = mutableMapOf<String, FrozenCapture>()
    private val capture = CompanionDrawingCapture(bridge, gecko, { tab.takeUnless { closed } })
    var showingCompanionMenu = false
    private val live = CompanionLiveWatch(activity.window, gecko, panel, host.watchPolicy, host.watchAudit,
        presence, ::pageState) { showingCompanionMenu }
    private val tools = B35PageTools(activity, viewport, gecko, rail, this) { live.session }
        .also { it.onDrawingClosed = onDrawingClosed }
    val drawing get() = tools.isDrawing

    override fun pageState(): ViewPageState {
        val state = authority()
        val page = projection.current(tab)?.let {
            documentId = it.documentId
            val protected = nativeOverlays(it)
            if (protected.isEmpty()) it else it.copy(protectedRegions = protected)
        }
        return state.copy(
            page = page?.let { live.includeTargets(it, state.attachmentId) },
            captures = if (state.attachmentId != null && captureAttachment == state.attachmentId) captures else emptyMap(),
            inputPermit = live.permit,
        )
    }

    /** Page CSS bounds occupied by native siblings above Gecko, including B29's toolbar reveal strip. */
    private fun nativeOverlays(page: ViewPageGeometry): List<PageBox> {
        val visible = Rect()
        val origin = Point()
        if (!gecko.getGlobalVisibleRect(visible, origin)) return listOf(page.viewport)
        val surface = PageBox(origin.x.toDouble(), origin.y.toDouble(),
            (origin.x + gecko.width).toDouble(), (origin.y + gecko.height).toDouble())
        return buildList {
            var child: View = gecko
            while (child !is CompanionBrowser) {
                val parent = child.parent as? ViewGroup ?: break
                if (parent is FrameLayout) {
                    for (i in parent.indexOfChild(child) + 1 until parent.childCount) {
                        val sibling = parent.getChildAt(i)
                        if (!sibling.isShown || sibling.id == R.id.b35_marks_layer || sibling.id == R.id.b35_drawing_overlay) continue
                        val rect = Rect()
                        val measured = sibling.getGlobalVisibleRect(rect)
                        if (sibling.id == R.id.companion_panel && !measured) {
                            add(page.viewport)
                        } else if (measured && rect.intersect(visible)) {
                            val bounds = PageBox(rect.left.toDouble(), rect.top.toDouble(), rect.right.toDouble(), rect.bottom.toDouble())
                            add(surface.project(bounds, page.viewport))
                        }
                    }
                }
                child = parent
            }
        }
    }

    override fun captureForDrawing(): CompletableFuture<RedactedDrawingFrame?> {
        val overlay = viewport.findViewById<View>(R.id.b35_drawing_overlay)
        return capture.capture(::pageState) { stage -> overlay?.post { overlay.setTag(R.id.b35_drawing_overlay, stage) } }
    }

    override fun addDrawing(attachment: DrawingAttachment) = stage(attachment)

    fun beginDrawing(): ViewStepResult {
        refreshGeometry()
        return tools.beginDrawing()
    }

    fun cancelDrawing() = tools.cancelDrawing()

    fun refresh() {
        if (closed) return
        checkDocument()
        val state = authority()
        // An idle attachment has no marks to position. Draw, Send and view steps request
        // their first layout explicitly, leaving the page-map port free for the owner's read.
        if (drawing || state.attachmentId != null && state.viewAllowed) refreshGeometry(start = drawing)
        live.sync()
        tools.onPageStateChanged()
    }

    private fun refreshGeometry(start: Boolean = true) {
        projection.refresh(tab, start) {
            if (!closed) {
                checkDocument()
                tools.onPageStateChanged()
            }
        }
    }

    private fun checkDocument() {
        val next = projection.documentVersion
        if (document == next) {
            if (bridge.isReady) hadDocument = true
            return
        }
        val departed = hadDocument
        document = next
        documentId = null
        hadDocument = bridge.isReady
        if (!departed) return // First connect can finish a draw requested while the page map was loading.
        captures.clear()
        live.stop()
        tools.onNavigation()
        onDocumentChanged()
    }

    /** Recheck the selected attach after the read, including authority changes at the same URL. */
    fun applyViewStep(step: JSONObject, attachment: CompanionAttachment): CompletableFuture<ViewStepResult> {
        fun currentPermit(): WatchInputState.Permit? {
            val state = pageState()
            return live.permit.takeIf {
                !closed && document == projection.documentVersion && state.attachmentId == attachment.marksId &&
                    state.viewAllowed && !state.approvalWaiting &&
                    (state.mode == ViewSessionMode.WATCH || state.mode == ViewSessionMode.LIVE)
            }
        }
        val bindTargets = if (attachment.mode == ViewSessionMode.LIVE && step.optString("kind") in LIVE_OVERLAYS)
            ({ live.bindForStep(tools, projection.documentVersion) }) else null
        return projection.dispatchViewStep(tab, ::currentPermit, bindTargets) { tools.applyViewStep(step) }
    }

    private fun rememberCapture(attachment: CompanionAttachment, id: String, anchor: FrozenCapture) {
        if (closed || document != projection.documentVersion ||
            anchor.documentId != (projection.current(tab)?.documentId ?: documentId) ||
            authority().attachmentId != attachment.marksId) return
        if (captureAttachment != attachment.marksId) captures.clear()
        captureAttachment = attachment.marksId
        captures[id] = anchor
    }

    fun prepareSend(attachment: CompanionAttachment, drafts: List<CaptureDraft>): CompletableFuture<Unit> {
        // Resume at the Send tap. A subsequent page touch revokes even a pending geometry read.
        val consent = live.ownerSent(attachment) ?: return CompletableFuture.completedFuture(Unit)
        if (attachment.mode != ViewSessionMode.LIVE) return CompletableFuture.completedFuture(Unit)
        val sharing = drafts.filter { it.sharesViewTargetsWith(tab) }
        if (sharing.isEmpty()) return CompletableFuture.completedFuture(Unit)
        val version = projection.documentVersion
        return projection.read(tab).thenApply {
            // Closing the IME can invalidate geometry on this same document. The guarded effect
            // reads its own current layout after the owner commits these IDs.
            if (bridge.isReady && projection.documentVersion == version && live.permit === consent) {
                live.prepareSend(sharing, version)
            }
        }
    }

    fun shared(attachment: CompanionAttachment, sent: List<SentCapture>) {
        for (capture in sent) capture.draft.drawing?.let { drawing ->
            rememberCapture(attachment, capture.id, drawing.attachment.anchor(drawing.expanded))
        }
        live.shared(sent)
    }

    fun stop() {
        tools.stop()
        clearAttachment()
    }

    fun attachmentChanged() {
        tools.onNavigation()
        clearAttachment()
    }

    private fun clearAttachment() {
        live.stop()
        captureAttachment = null
        captures.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        tools.close()
        live.close()
        capture.close()
        projection.release()
        captures.clear()
    }

    private companion object {
        val LIVE_OVERLAYS = setOf("highlight", "dim", "hide")
    }
}

internal val CompanionAttachment.marksId: String get() = "$sessionId:$version"
