// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONObject
import org.lemma.browser.agent.watch.MarksPresentation
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.PageMark
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewRefusal
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.ViewStep
import org.lemma.browser.agent.watch.ViewStepDecode
import org.lemma.browser.agent.watch.ViewStepExecutor
import org.lemma.browser.agent.watch.ViewStepResult
import org.lemma.browser.agent.watch.ViewStepWire
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuRegistry
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionDrawingHost
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

/**
 * One page layer per mounted owner tab. Mount outside browser chrome and wire navigation, layout and
 * Stop from the same owner lifecycle as Companion. The chip goes in a native rail above the page.
 * Construct and call on the Android UI thread.
 */
class B35PageTools(
    private val activity: Activity,
    private val viewport: FrameLayout,
    private val gecko: GeckoView,
    private val chipRail: ViewGroup,
    private val companion: CompanionDrawingHost,
    private val watch: () -> WatchSession? = { null },
) : AutoCloseable {
    private val session = requireNotNull(gecko.session)
    private val main = Handler(Looper.getMainLooper())
    private var drawing: DrawOverlay? = null
    private var details: AlertDialog? = null
    private var stoppedAttach: String? = null
    private var closed = false
    private var captureRevision = 0L
    private var captureRetry: Runnable? = null
    private var geckoAccessibility = gecko.importantForAccessibility
    private var previousFocus: View? = null

    private val clearChip = Button(activity).apply {
        id = R.id.b35_marks_clear
        visibility = View.GONE
        isAllCaps = false
        setTextColor(marksColors(activity).trustAi.toInt())
        setOnClickListener { clearMarks() }
    }
    private val executor = ViewStepExecutor(
        ::markState, ::scroll,
        watchOverlay = { command, authorized -> watch()?.takeIf { it.isMountedOn(gecko) }?.apply(command, authorized)
            ?: CompletableFuture.completedFuture(false) },
        changed = ::refresh,
    )
    private val marks = MarksLayer(activity, ::presentation, ::surface, ::showDetails, ::refresh)
    private var lastPresentation: MarksPresentation? = null
    private var entries: (() -> Unit)? = null
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        refresh()
        true
    }
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            main.post { close() }
        }
    }

    init {
        require(gecko.parent === viewport && chipRail !== viewport &&
            generateSequence(chipRail.parent) { it.parent }.none { it === viewport }) {
            "Marks need a separate page viewport and native toolbar rail"
        }
        viewport.addView(marks, pageOverlayLayout())
        chipRail.addView(clearChip)
        viewport.viewTreeObserver.addOnPreDrawListener(preDraw)
        gecko.addOnAttachStateChangeListener(detach)
    }

    /** A shared entry point for the Companion pen, Ask long-press, toolbar and B30 menu. */
    fun bindDrawingEntries(
        menu: MenuRegistry,
        composerPen: View,
        askButton: View,
        toolbarShortcut: View,
        closeCompanion: () -> Unit,
    ) {
        entries?.invoke()
        if (session.settings.usePrivateMode || companion.pageState().privateTab) {
            composerPen.visibility = View.GONE
            toolbarShortcut.visibility = View.GONE
            return
        }
        composerPen.contentDescription = activity.getString(R.string.b35_draw)
        toolbarShortcut.contentDescription = activity.getString(R.string.b35_draw)
        fun launch() {
            closeCompanion()
            main.post { beginDrawing() }
        }
        composerPen.setOnClickListener { launch() }
        toolbarShortcut.setOnClickListener { launch() }
        askButton.setOnLongClickListener {
            launch()
            true
        }
        menu.register(MenuIds.DrawToAsk, { !it.isPrivate }) { launch() }
        entries = {
            composerPen.setOnClickListener(null)
            toolbarShortcut.setOnClickListener(null)
            askButton.setOnLongClickListener(null)
            menu.unregister(MenuIds.DrawToAsk)
        }
    }

    fun beginDrawing(): ViewStepResult {
        val state = companion.pageState()
        if (privatePage(state)) return ViewStepResult(ViewRefusal.DENIED)
        if (state.neverAsk) {
            notify(R.string.b35_ask_off)
            return ViewStepResult(ViewRefusal.NEVER_ASK)
        }
        if (!usable() || state.page == null || state.approvalWaiting || state.sheetOpen || drawing != null) {
            return ViewStepResult(ViewRefusal.REGION)
        }
        val surface = surface() ?: return ViewStepResult(ViewRefusal.REGION)
        // Drawing freezes the full page surface. If a browser chrome inset or secure system surface
        // changes its dimensions, the Companion must provide a new proof for the smaller page first.
        if (surface.top != 0.0 || surface.right != gecko.width.toDouble() || surface.bottom != gecko.height.toDouble()) {
            return ViewStepResult(ViewRefusal.REGION)
        }
        val overlay = DrawOverlay(activity,
            ownerGesture = { event ->
                if (!closed && gecko.session === session) session.panZoomController.onTouchEvent(event)
            },
            gestureStarted = ::retireCapture,
            gestureEnded = { active -> queueCapture(active, captureRevision, attempts = 25) },
            cancel = ::cancelDrawing,
            ask = ::finishDrawing,
        )
        drawing = overlay
        geckoAccessibility = gecko.importantForAccessibility
        gecko.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        previousFocus = activity.currentFocus
        viewport.addView(overlay, pageOverlayLayout())
        overlay.bringToFront()
        overlay.isFocusableInTouchMode = true
        gecko.clearFocus()
        overlay.requestFocus()
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(overlay.windowToken, 0)
        refresh()
        captureDrawing(overlay, captureRevision, attempts = 25)
        return ViewStepResult()
    }

    /** Raw v2 steps arrive from the authenticated Watch/Live host. */
    fun applyViewStep(step: JSONObject): CompletableFuture<ViewStepResult> {
        val state = markState()
        if (state.neverAsk) return CompletableFuture.completedFuture(ViewStepResult(ViewRefusal.NEVER_ASK))
        return when (val decoded = ViewStepWire.decode(step)) {
            is ViewStepDecode.Valid -> executor.execute(decoded.step)
            is ViewStepDecode.Refused -> CompletableFuture.completedFuture(ViewStepResult(decoded.reason))
        }
    }

    /** Add these IDs to an owner-shared Live page map after Send, and retain their bindings locally. */
    fun readLiveWatchTargets(): CompletableFuture<Map<String, ViewPageElement>> {
        val before = companion.pageState()
        val page = before.page
        val source = watch()?.takeIf { it.isMountedOn(gecko) }
        if (!usable() || source == null || page == null || !watchTargetsAllowed(before)) {
            return CompletableFuture.completedFuture(emptyMap())
        }
        return source.readViewTargets().handle { targets, failure ->
            if (closed) return@handle emptyMap()
            val now = companion.pageState()
            if (failure != null || targets == null || !usable() || !watchTargetsAllowed(now) || now.attachmentId != before.attachmentId ||
                now.page != page || targets.viewport != page.viewport || !matchesSurface(page.viewport)) {
                emptyMap()
            } else targets.elements.filterValues { element ->
                !page.overlapsSecure(element.bounds) && page.protectedRegions.none(element.bounds::intersects)
            }
        }
    }

    private fun watchTargetsAllowed(state: ViewPageState): Boolean =
        !privatePage(state) && !state.neverAsk && !state.approvalWaiting && state.viewAllowed &&
            state.mode == ViewSessionMode.LIVE && !state.attachmentId.isNullOrEmpty() && state.attachmentId != stoppedAttach

    /** The owner has closed the sheet. Return false to let B34 use its native-outline fallback. */
    fun showOnPage(elementId: String): Boolean {
        return executor.execute(ViewStep.ScrollTo(elementId)).getNow(ViewStepResult(ViewRefusal.REGION)).refusal == null
    }

    /** Retire any local drawing, capture callback and displayed detail before a top-level load or tab switch. */
    fun onNavigation() {
        details?.dismiss()
        cancelDrawing()
        executor.clear()
    }

    /** Called by the same Stop that ends the Companion session. */
    fun stop() {
        stoppedAttach = companion.pageState().attachmentId
        onNavigation()
        watch()?.takeIf { it.isMountedOn(gecko) }?.pause()
    }

    /** Republish after a page-map layout, sheet or attachment change, including changes without an Android layout. */
    fun onPageStateChanged() = refresh()

    fun cancelDrawing() {
        val overlay = drawing ?: return
        drawing = null
        retireCapture()
        viewport.removeView(overlay)
        overlay.close()
        gecko.importantForAccessibility = geckoAccessibility
        previousFocus?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus()
        previousFocus = null
        refresh()
    }

    private fun retireCapture() {
        captureRevision++
        captureRetry?.let(main::removeCallbacks)
        captureRetry = null
    }

    private fun queueCapture(overlay: DrawOverlay, revision: Long, attempts: Int) {
        if (drawing !== overlay || revision != captureRevision || closed) return
        captureRetry?.let(main::removeCallbacks)
        if (attempts == 0) {
            notify(R.string.b35_capture_unavailable)
            return
        }
        val retry = Runnable {
            captureRetry = null
            captureDrawing(overlay, revision, attempts - 1)
        }
        captureRetry = retry
        main.postDelayed(retry, 100)
    }

    private fun captureDrawing(overlay: DrawOverlay, revision: Long, attempts: Int) {
        if (drawing !== overlay || revision != captureRevision || closed) return
        val state = companion.pageState()
        if (!drawingAllowed(state)) {
            cancelDrawing()
            return
        }
        val page = state.page
        if (page == null || !usable() || !matchesSurface(page.viewport)) {
            queueCapture(overlay, revision, attempts)
            return
        }
        val documentId = page.documentId
        val capture = try {
            companion.captureForDrawing()
        } catch (_: RuntimeException) {
            notify(R.string.b35_capture_unavailable)
            return
        }
        capture.whenComplete { frame, _ ->
            main.post {
                if (drawing !== overlay || revision != captureRevision || closed) {
                    frame?.close()
                    return@post
                }
                val now = companion.pageState()
                val latest = now.page
                val eligible = drawingAllowed(now) && (latest == null || documentId == latest.documentId)
                if (!eligible || frame == null || frame.page.documentId != documentId ||
                    frame.page.viewport != latest?.viewport || !usable() || !matchesSurface(frame.page.viewport)) {
                    frame?.close()
                    if (eligible && (now.page != page || !matchesSurface(page.viewport))) queueCapture(overlay, revision, attempts)
                    else if (eligible) notify(R.string.b35_capture_unavailable)
                    else cancelDrawing()
                } else {
                    overlay.showFrame(frame)
                }
            }
        }
    }

    private fun finishDrawing(frame: RedactedDrawingFrame, strokes: List<DrawingStroke>) {
        val state = companion.pageState()
        if (!drawingAllowed(state) || !usable() || state.page?.documentId != frame.page.documentId) {
            cancelDrawing()
            return
        }
        val attachment = frame.attachment(strokes)
        if (attachment == null) {
            notify(R.string.b35_capture_unavailable)
            return
        }
        cancelDrawing()
        companion.addDrawing(attachment)
    }

    private fun drawingAllowed(state: ViewPageState): Boolean =
        !privatePage(state) && !state.neverAsk && !state.sheetOpen && !state.approvalWaiting

    private fun privatePage(state: ViewPageState): Boolean = session.settings.usePrivateMode || state.privateTab

    private fun usable(): Boolean = !closed && activity.hasWindowFocus() && !activity.isFinishing &&
        !activity.isDestroyed && gecko.isAttachedToWindow && gecko.isShown && gecko.session === session && session.isOpen

    private fun markState(): ViewPageState {
        val state = companion.pageState()
        val page = state.page
        val activeSurface = page != null && matchesSurface(page.viewport) && gecko.isShown
        return state.copy(
            page = page.takeIf { activeSurface && !closed },
            privateTab = privatePage(state),
            sheetOpen = state.sheetOpen || drawing != null || details != null || !usable(),
            attachmentId = state.attachmentId.takeUnless { closed || it == stoppedAttach || gecko.session !== session },
        )
    }

    private fun surface(): PageBox? {
        if (gecko.session !== session || gecko.parent !== viewport || gecko.left != marks.left || gecko.top != marks.top ||
            gecko.width != marks.width || gecko.height != marks.height || !session.isOpen) return null
        val bounds = Rect()
        session.getSurfaceBounds(bounds)
        val area = PageBox(bounds.left.toDouble(), bounds.top.toDouble(), bounds.right.toDouble(), bounds.bottom.toDouble())
        val layer = PageBox(0.0, 0.0, marks.width.toDouble(), marks.height.toDouble())
        return area.takeIf(layer::contains)
    }

    private fun matchesSurface(page: PageBox): Boolean {
        val available = surface() ?: return false
        val expected = page.rect()
        val transform = Matrix()
        session.getPageToSurfaceMatrix(transform)
        transform.mapRect(expected)
        return page.valid && abs(expected.left - available.left) <= 2 && abs(expected.top - available.top) <= 2 &&
            abs(expected.right - available.right) <= 2 && abs(expected.bottom - available.bottom) <= 2
    }

    private fun scroll(visible: PageBox, target: PageBox): Boolean {
        if (!usable()) return false
        session.panZoomController.scrollBy(
            ScreenLength.fromVisualViewportWidth((target.centerX - visible.centerX) / visible.width),
            ScreenLength.fromVisualViewportHeight((target.centerY - visible.centerY) / visible.height),
            PanZoomController.SCROLL_BEHAVIOR_AUTO,
        )
        return true
    }

    private fun presentation(): MarksPresentation = executor.presentation()

    private fun refresh() {
        if (closed) return
        val state = companion.pageState()
        if (details != null && (state.sheetOpen || state.approvalWaiting || state.neverAsk || privatePage(state))) {
            details?.dismiss()
        }
        if (drawing != null && (!drawingAllowed(state) || gecko.session !== session)) cancelDrawing()
        val visible = presentation()
        if (visible == lastPresentation) return
        lastPresentation = visible
        clearChip.text = activity.getString(R.string.b35_marks_clear, visible.count)
        clearChip.visibility = if (visible.count == 0) View.GONE else View.VISIBLE
        marks.alpha = if (visible.visible.isEmpty() && visible.outline == null) 0f else 1f
        marks.invalidate()
        if (visible.outline != null) marks.postInvalidateDelayed(1_000)
    }

    private fun clearMarks() {
        details?.dismiss()
        executor.clear()
    }

    private fun showDetails(mark: PageMark) {
        if (!usable() || details != null) return
        val text = mark.label ?: mark.number?.toString()
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.b35_mark_details)
            .setMessage(text).setNegativeButton(android.R.string.ok, null)
        if (text != null) dialog.setPositiveButton(R.string.b35_copy) { _, _ ->
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.b35_mark_details), text))
        }
        details = dialog.create().apply {
            setOnDismissListener {
                details = null
                refresh()
            }
        }
        details?.show()
        refresh()
    }

    private fun notify(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()

    private fun pageOverlayLayout() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.START)

    override fun close() {
        if (closed) return
        closed = true
        onNavigation()
        entries?.invoke()
        entries = null
        gecko.removeOnAttachStateChangeListener(detach)
        val observer = viewport.viewTreeObserver
        if (observer.isAlive) observer.removeOnPreDrawListener(preDraw)
        viewport.removeView(marks)
        chipRail.removeView(clearChip)
    }
}
