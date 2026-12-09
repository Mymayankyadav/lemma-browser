// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import java.util.concurrent.CompletableFuture

enum class ViewSessionMode { WATCH, LIVE, LOOKUP, DRIVE, NONE }

data class ViewPageState(
    val page: ViewPageGeometry?,
    val mode: ViewSessionMode = ViewSessionMode.NONE,
    /** Non-null only for the current, authenticated attach. A new attach must use a new ID. */
    val attachmentId: String? = null,
    val neverAsk: Boolean = false,
    val privateTab: Boolean = false,
    val approvalWaiting: Boolean = false,
    val sheetOpen: Boolean = false,
    val captures: Map<String, FrozenCapture> = emptyMap(),
    /** The host's site-rule decision for WatchAction.VIEW. */
    val viewAllowed: Boolean = false,
    /** The native Companion panel is the only open sheet. Its overlap is in the page's protected regions. */
    val onlyCompanionPanelOpen: Boolean = false,
) {
    internal fun sessionRefusal(): ViewRefusal? = when {
        neverAsk -> ViewRefusal.NEVER_ASK
        privateTab || approvalWaiting || !viewAllowed || attachmentId.isNullOrEmpty() ||
            mode != ViewSessionMode.WATCH && mode != ViewSessionMode.LIVE -> ViewRefusal.DENIED
        else -> null
    }
}

data class PositionedMark(val mark: PageMark, val bounds: PageBox)
data class MarksPresentation(
    val count: Int,
    val viewport: PageBox?,
    val visible: List<PositionedMark>,
    val outline: PositionedMark? = null,
)

/** Rule boundary for steps in the view class. Its only effects are native marks, trusted scrolling and BF4 overlays. */
class ViewStepExecutor(
    private val current: () -> ViewPageState,
    private val scrollTo: (PageBox, PageBox) -> Boolean,
    private val watchOverlay: (WatchCommand, () -> Boolean) -> CompletableFuture<Boolean>,
    private val changed: () -> Unit,
    private val timeMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Authority(val documentId: String, val attachmentId: String)
    private data class Resolved(val bounds: PageBox?, val refusal: ViewRefusal? = null)
    private data class Outline(val target: MarkTarget.Element, val expiresIfUnshown: Long, var firstShown: Long? = null)

    private var authority: Authority? = null
    private var marks = emptyList<PageMark>()
    private var outline: Outline? = null

    fun execute(step: ViewStep): CompletableFuture<ViewStepResult> {
        val state = current()
        prune(state)
        state.sessionRefusal()?.let { return result(it) }
        if (step == ViewStep.ClearMarks) {
            clear()
            return result()
        }
        val page = state.page ?: return result(ViewRefusal.REGION)
        if (!page.viewport.valid) return result(ViewRefusal.REGION)
        if (state.sheetOpen && !(state.onlyCompanionPanelOpen && step is ViewStep.Annotate)) return result(ViewRefusal.REGION)
        return when (step) {
            is ViewStep.Annotate -> annotate(state, page, step.marks)
            is ViewStep.ScrollTo -> scroll(state, page, step.elementId)
            is ViewStep.Overlay -> overlay(state, page, step)
            is ViewStep.Say -> result(ViewRefusal.DENIED) // Companion handles replies.
            ViewStep.ClearMarks -> result()
        }
    }

    fun presentation(): MarksPresentation {
        val state = current()
        prune(state)
        val page = state.page
        if (state.approvalWaiting || state.sheetOpen || page == null || !page.viewport.valid) {
            return MarksPresentation(marks.size, null, emptyList())
        }
        val visible = marks.mapNotNull { mark ->
            val positioned = resolve(state, page, mark.target, onScreen = false)
            positioned.bounds?.takeIf(page.viewport::intersects)?.let { PositionedMark(mark, it) }
        }
        return MarksPresentation(marks.size, page.viewport, visible, activeOutline(state, page))
    }

    /** Owner Clear, and the browser's Stop and navigation lifecycle hooks. */
    fun clear() {
        if (marks.isEmpty() && outline == null) return
        authority = null
        marks = emptyList()
        outline = null
        changed()
    }

    private fun prune(state: ViewPageState) {
        val bound = authority ?: return
        // A temporarily unavailable layout can hide marks. The navigation hook clears them
        // immediately, even before the next page-map document is available.
        if (state.neverAsk || state.privateTab || !state.viewAllowed || state.attachmentId != bound.attachmentId ||
            state.mode != ViewSessionMode.WATCH && state.mode != ViewSessionMode.LIVE ||
            state.page?.documentId?.let { it != bound.documentId } == true) {
            clear()
        }
    }

    private fun annotate(state: ViewPageState, page: ViewPageGeometry, additions: List<PageMark>): CompletableFuture<ViewStepResult> {
        if (additions.size > MAX_MARKS - marks.size) return result(ViewRefusal.TOO_MANY_MARKS)
        if (additions.isEmpty()) return result(ViewRefusal.REGION)
        for (mark in additions) {
            mark.refusal()?.let { return result(it) }
            resolve(state, page, mark.target, onScreen = true).refusal?.let { return result(it) }
        }
        authority = Authority(page.documentId, requireNotNull(state.attachmentId))
        marks = marks + additions
        changed()
        return result()
    }

    private fun scroll(state: ViewPageState, page: ViewPageGeometry, elementId: String): CompletableFuture<ViewStepResult> {
        val target = element(page, elementId)
        target.refusal?.let { return result(it) }
        val bounds = target.bounds ?: return result(ViewRefusal.REGION)
        if (page.protectedRegions.any(bounds::intersects) || !scrollTo(page.viewport, bounds)) return result(ViewRefusal.REGION)
        authority = Authority(page.documentId, requireNotNull(state.attachmentId))
        outline = Outline(MarkTarget.Element(elementId), timeMillis() + 3_000)
        changed()
        return result()
    }

    private fun activeOutline(state: ViewPageState, page: ViewPageGeometry): PositionedMark? {
        val active = outline ?: return null
        val now = timeMillis()
        val expiry = active.firstShown?.plus(1_000) ?: active.expiresIfUnshown
        if (now >= expiry) {
            outline = null
            return null
        }
        val bounds = resolve(state, page, active.target, onScreen = false).bounds
            ?.takeIf(page.viewport::intersects) ?: return null
        if (active.firstShown == null) active.firstShown = now
        return PositionedMark(PageMark(MarkType.BOX, active.target), bounds)
    }

    private fun overlay(state: ViewPageState, page: ViewPageGeometry, step: ViewStep.Overlay): CompletableFuture<ViewStepResult> {
        if (state.mode != ViewSessionMode.LIVE || step.operation == WatchOperation.REORDER) return result(ViewRefusal.DENIED)
        if (step.elementIds.size > 50) return result(ViewRefusal.REGION)
        val ids = step.elementIds.distinct()
        val anchors = ids.map { id ->
            resolve(state, page, MarkTarget.Element(id), onScreen = true).refusal?.let { return result(it) }
            page.elements[id]?.watchItem ?: return result(ViewRefusal.REGION)
        }
        if (anchors.isEmpty()) return result()
        val snapshot = anchors.first().snapshot
        if (anchors.any { it.snapshot != snapshot }) return result(ViewRefusal.REGION)
        val command = try {
            WatchCommand(step.operation, snapshot, anchors.map(WatchItemAnchor::ref).distinct())
        } catch (_: IllegalArgumentException) {
            return result(ViewRefusal.REGION)
        }
        fun canDispatch(): Boolean {
            val now = current()
            val layout = now.page ?: return false
            return now.sessionRefusal() == null && !now.sheetOpen && now.mode == ViewSessionMode.LIVE &&
                now.attachmentId == state.attachmentId && layout.documentId == page.documentId &&
                ids.all { id ->
                    layout.elements[id]?.watchItem == page.elements[id]?.watchItem &&
                        resolve(now, layout, MarkTarget.Element(id), onScreen = true).refusal == null
                }
        }
        return watchOverlay(command, ::canDispatch).handle { applied, failure ->
            ViewStepResult(if (failure == null && applied == true) null else ViewRefusal.REGION)
        }
    }

    private fun resolve(
        state: ViewPageState,
        page: ViewPageGeometry,
        target: MarkTarget,
        onScreen: Boolean,
    ): Resolved {
        val resolved = when (target) {
            is MarkTarget.Element -> element(page, target.id)
            is MarkTarget.Capture -> {
                val frozen = state.captures[target.id]
                if (frozen == null || frozen.documentId != page.documentId || frozen.layoutId == null ||
                    frozen.layoutId != page.layoutId) return refused(ViewRefusal.REGION)
                val bounds = frozen.resolve(target.rect) ?: return refused(ViewRefusal.REGION)
                if (frozen.redactedPixels.any(target.rect.box()::intersects) || page.overlapsSecure(bounds)) {
                    return refused(ViewRefusal.SECURE_FIELD)
                }
                Resolved(bounds)
            }
        }
        val box = resolved.bounds ?: return resolved
        // Reject any overlap with browser surfaces, even if part of the target would be visible.
        if (page.protectedRegions.any(box::intersects)) return refused(ViewRefusal.REGION)
        return if (onScreen && !page.viewport.contains(box)) refused(ViewRefusal.REGION) else resolved
    }

    private fun element(page: ViewPageGeometry, id: String): Resolved {
        if (!pageMapElementId.matches(id)) return refused(ViewRefusal.REGION)
        val element = page.elements[id] ?: return refused(ViewRefusal.REGION)
        if (!element.bounds.valid) return refused(ViewRefusal.REGION)
        return if (element.secure || page.overlapsSecure(element.bounds)) refused(ViewRefusal.SECURE_FIELD)
        else Resolved(element.bounds)
    }

    private fun refused(reason: ViewRefusal) = Resolved(null, reason)

    private fun result(reason: ViewRefusal? = null) = CompletableFuture.completedFuture(ViewStepResult(reason))
}
