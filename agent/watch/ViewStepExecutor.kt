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
    /** The mounted input observer's current owner consent, for steps crossing a later layout read. */
    val inputPermit: WatchInputState.Permit? = null,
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
    private class Annotation(
        val marks: List<PageMark>,
        val captures: Map<String, FrozenCapture>,
        val permit: WatchInputState.Permit?,
    ) {
        // A single reply can use captures taken in different layouts.
        val unverified = marks.mapTo(mutableSetOf(), PageMark::target)
        val reply = CompletableFuture<ViewStepResult>()
    }

    private var authority: Authority? = null
    private var marks = emptyList<PageMark>()
    private val held = mutableListOf<Annotation>()
    private val count get() = marks.size + held.sumOf { it.marks.size }
    private var outline: Outline? = null

    fun execute(step: ViewStep): CompletableFuture<ViewStepResult> {
        val state = current()
        if (step == ViewStep.ClearMarks && state.sessionRefusal() == null) {
            clear()
            return result()
        }
        update(state)
        state.sessionRefusal()?.let { return result(it) }
        if (state.sheetOpen && !(state.onlyCompanionPanelOpen && step is ViewStep.Annotate)) return result(ViewRefusal.REGION)
        if (step is ViewStep.Annotate) return annotate(state, step.marks)
        val page = state.page?.takeIf { it.viewport.valid } ?: return result(ViewRefusal.REGION)
        return when (step) {
            is ViewStep.ScrollTo -> scroll(state, page, step.elementId)
            is ViewStep.Overlay -> overlay(state, page, step)
            else -> result(ViewRefusal.DENIED) // Companion handles say.
        }
    }

    fun presentation(): MarksPresentation = presentation(drawing = true)

    // Visibility checks and hit tests can run as soon as Gecko accepts a scroll,
    // before the first frame containing its outline has been drawn.
    fun presentation(drawing: Boolean): MarksPresentation {
        val state = current()
        update(state)
        val page = state.page
        if (state.approvalWaiting || state.sheetOpen || page == null || !page.viewport.valid) {
            return MarksPresentation(count, null, emptyList())
        }
        val visible = marks.mapNotNull { mark ->
            val positioned = resolve(state, page, mark.target, onScreen = false)
            positioned.bounds?.takeIf(page.viewport::intersects)?.let { PositionedMark(mark, it) }
        }
        return MarksPresentation(count, page.viewport, visible, activeOutline(state, page, drawing))
    }

    /** Owner Clear, and the browser's Stop and navigation lifecycle hooks. */
    fun clear() = clear(ViewRefusal.REGION)

    private fun clear(reason: ViewRefusal) {
        if (marks.isEmpty() && held.isEmpty() && outline == null) return
        val retired = held.toList()
        held.clear()
        authority = null
        marks = emptyList()
        outline = null
        retired.forEach { it.reply.complete(ViewStepResult(reason)) }
        changed()
    }

    private fun update(state: ViewPageState) {
        val bound = authority ?: return
        // A temporarily unavailable layout can hide marks. The navigation hook clears them
        // immediately, even before the next page-map document is available.
        if (state.neverAsk || state.privateTab || !state.viewAllowed || state.attachmentId != bound.attachmentId ||
            state.mode != ViewSessionMode.WATCH && state.mode != ViewSessionMode.LIVE ||
            state.page?.documentId?.let { it != bound.documentId } == true) {
            clear(state.sessionRefusal() ?: if (state.attachmentId != bound.attachmentId) ViewRefusal.DENIED else ViewRefusal.REGION)
            return
        }
        if (held.isEmpty()) return
        // Complete futures only after updating the list: a result callback can deliver another step or Clear.
        val completed = mutableListOf<Pair<Annotation, ViewStepResult>>()
        val iterator = held.iterator()
        while (iterator.hasNext()) {
            val batch = iterator.next()
            if (batch.reply.isCancelled) {
                iterator.remove()
                continue
            }
            val outcome = when {
                state.approvalWaiting -> ViewStepResult(ViewRefusal.DENIED)
                // Opening the Companion's Hide menu temporarily takes window focus from Gecko.
                state.sheetOpen && !state.onlyCompanionPanelOpen -> continue
                state.inputPermit !== batch.permit -> ViewStepResult(ViewRefusal.DENIED)
                state.page?.viewport?.valid != true -> continue
                else -> placement(state, bound.documentId, batch) ?: continue
            }
            // A held reply keeps its original permit until its first drawable layout.
            if (outcome.refusal == null && state.sheetOpen) continue
            iterator.remove()
            if (outcome.refusal == null) marks = marks + batch.marks
            completed.add(batch to outcome)
        }
        if (held.isEmpty() && marks.isEmpty() && outline == null) authority = null
        completed.forEach { (batch, outcome) -> batch.reply.complete(outcome) }
    }

    private fun annotate(state: ViewPageState, additions: List<PageMark>): CompletableFuture<ViewStepResult> {
        if (additions.size > MAX_MARKS - count) return result(ViewRefusal.TOO_MANY_MARKS)
        if (additions.isEmpty()) return result(ViewRefusal.REGION)
        for (mark in additions) mark.refusal()?.let { return result(it) }
        val captures = additions.mapNotNull { (it.target as? MarkTarget.Capture)?.id }.associateWith {
            state.captures[it] ?: return result(ViewRefusal.REGION)
        }
        // A just-invalidated live map cannot invalidate a committed frozen image.
        val document = state.page?.documentId ?: authority?.documentId ?: captures.values.firstOrNull()?.documentId
            ?: return result(ViewRefusal.REGION)
        val batch = Annotation(additions.toList(), captures, state.inputPermit)
        val outcome = placement(state, document, batch)
        outcome?.refusal?.let { return result(it) }
        authority = Authority(document, requireNotNull(state.attachmentId))
        if (outcome == null) held.add(batch) else {
            marks = marks + batch.marks
            batch.reply.complete(outcome)
        }
        changed()
        return batch.reply
    }

    /** Null means at least one valid frozen target still needs its own verified layout. */
    private fun placement(state: ViewPageState, document: String, batch: Annotation): ViewStepResult? {
        if (batch.captures.any { (id, frozen) -> state.captures[id] != frozen }) return ViewStepResult(ViewRefusal.REGION)
        var captureInLayout = batch.captures.isEmpty()
        for (mark in batch.marks) {
            val target = resolve(state, state.page, mark.target, onScreen = true, document = document)
            target.refusal?.let { return ViewStepResult(it) }
            if (target.bounds != null) {
                batch.unverified.remove(mark.target)
                if (mark.target is MarkTarget.Capture) captureInLayout = true
            }
        }
        return if (batch.unverified.isEmpty() && captureInLayout) ViewStepResult() else null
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

    private fun activeOutline(state: ViewPageState, page: ViewPageGeometry, drawing: Boolean): PositionedMark? {
        val active = outline ?: return null
        val now = timeMillis()
        val expiry = active.firstShown?.plus(1_000) ?: active.expiresIfUnshown
        if (now >= expiry) {
            outline = null
            return null
        }
        val bounds = resolve(state, page, active.target, onScreen = false).bounds
            ?.takeIf(page.viewport::intersects) ?: return null
        if (drawing && active.firstShown == null) active.firstShown = now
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
        page: ViewPageGeometry?,
        target: MarkTarget,
        onScreen: Boolean,
        document: String? = page?.documentId,
    ): Resolved {
        val resolved = when (target) {
            is MarkTarget.Element -> element(page?.takeIf { it.viewport.valid } ?: return refused(ViewRefusal.REGION), target.id)
            is MarkTarget.Capture -> {
                val frozen = state.captures[target.id] ?: return refused(ViewRefusal.REGION)
                if (frozen.documentId != document || frozen.layoutId.isNullOrEmpty()) return refused(ViewRefusal.REGION)
                val bounds = frozen.resolve(target.rect) ?: return refused(ViewRefusal.REGION)
                if (frozen.redactedPixels.any(target.rect.box()::intersects)) return refused(ViewRefusal.SECURE_FIELD)
                if (page?.viewport?.valid != true || page.layoutId != frozen.layoutId) return Resolved(null)
                if (page.overlapsSecure(bounds)) return refused(ViewRefusal.SECURE_FIELD)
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
