// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONObject
import org.lemma.browser.agent.watch.FrozenCapture
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewRefusal
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.ViewStepResult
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
    private val live = host.watchAudit?.let { audit ->
        CompanionLiveWatch(activity.window, gecko, panel, host.watchPolicy, audit, ::pageState)
    }
    private val tools = B35PageTools(activity, viewport, gecko, rail, this) { live?.session }
        .also { it.onDrawingClosed = onDrawingClosed }
    val drawing get() = tools.isDrawing

    override fun pageState(): ViewPageState {
        val state = authority()
        val page = projection.current(tab)?.also { documentId = it.documentId }
        return state.copy(
            page = page?.let { live?.includeTargets(it, state.attachmentId) ?: it },
            sheetOpen = state.sheetOpen || otherPageSurface(),
            captures = if (state.attachmentId != null && captureAttachment == state.attachmentId) captures else emptyMap(),
        )
    }

    // Transient native controls in the Gecko viewport (e.g. the selection toolbar and media
    // controls) protect the page even when a host has no separate approval or payment sheet.
    private fun otherPageSurface() = (0 until viewport.childCount).any { index ->
        val child = viewport.getChildAt(index)
        child !== gecko && child.id != R.id.b35_marks_layer && child.id != R.id.b35_drawing_overlay && child.isShown
    }

    override fun captureForDrawing(): CompletableFuture<RedactedDrawingFrame?> = capture.capture(::pageState)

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
        if (drawing || state.attachmentId != null && state.viewAllowed) refreshGeometry()
        live?.sync()
        tools.onPageStateChanged()
    }

    private fun refreshGeometry() {
        projection.refresh(tab) {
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
        live?.stop()
        tools.onNavigation()
        onDocumentChanged()
    }

    /** Recheck the selected attach after the read, including authority changes at the same URL. */
    fun applyViewStep(step: JSONObject, attachment: CompanionAttachment): CompletableFuture<ViewStepResult> {
        val started = document
        fun allowed(): Boolean {
            val state = pageState()
            return !closed && started == projection.documentVersion && state.attachmentId == attachment.marksId &&
                state.viewAllowed && !state.approvalWaiting &&
                state.mode in setOf(ViewSessionMode.WATCH, ViewSessionMode.LIVE)
        }
        if (!allowed()) return CompletableFuture.completedFuture(ViewStepResult(ViewRefusal.DENIED))
        return projection.read(tab).thenCompose {
            if (allowed()) tools.applyViewStep(step)
            else CompletableFuture.completedFuture(ViewStepResult(ViewRefusal.DENIED))
        }
    }

    fun rememberCapture(attachment: CompanionAttachment?, id: String, anchor: FrozenCapture) {
        if (closed || document != projection.documentVersion || attachment == null ||
            anchor.documentId != (projection.current(tab)?.documentId ?: documentId) ||
            authority().attachmentId != attachment.marksId) return
        if (captureAttachment != attachment.marksId) captures.clear()
        captureAttachment = attachment.marksId
        captures[id] = anchor
    }

    fun prepareSend(drafts: List<CaptureDraft>) =
        live?.prepareSend(tab, drafts, tools) ?: CompletableFuture.completedFuture(drafts)

    fun shared(drafts: List<CaptureDraft>) { live?.shared(drafts) }

    fun stop() {
        tools.stop()
        clearAttachment()
    }

    fun attachmentChanged() {
        tools.onNavigation()
        clearAttachment()
    }

    private fun clearAttachment() {
        live?.stop()
        captureAttachment = null
        captures.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        tools.close()
        live?.close()
        capture.close()
        projection.release()
        captures.clear()
    }
}

internal val CompanionAttachment.marksId: String get() = "$sessionId:$version"
