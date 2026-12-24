// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import kotlin.math.abs

enum class MiniState { FLOAT, DOCK_BOTTOM, DOCK_SIDE, BUBBLE, FULL }

enum class MiniFocus { WORKSPACE, BROWSER }

enum class MiniAction {
    RESTORE, EXPAND, CLOSE, DOCK, MINIMISE, FULL_SCREEN,
    MOVE_TOP, MOVE_BOTTOM, MOVE_LEFT, MOVE_RIGHT, MAKE_BIGGER, MAKE_SMALLER,
    SIZE_SMALL, SIZE_MEDIUM, SIZE_LARGE,
}

enum class MiniShortcut { TOGGLE, SWAP_FOCUS, ESCAPE }

data class HandOffToFullDrive(val taskId: String)

/** Device-independent coordinates in the host's usable content area. */
data class MiniBounds(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

data class MiniLayoutRequest(
    val bounds: MiniBounds?,
    val workspaceBounds: MiniBounds,
    val pageLayoutWidth: Float? = null,
    val pageScale: Float = 1f,
    val dockFraction: Float? = null,
    val dockCollapsed: Boolean = false,
    val omniboxOverWorkspace: Boolean = false,
)

internal val MiniState.isDocked: Boolean get() = this == MiniState.DOCK_BOTTOM || this == MiniState.DOCK_SIDE
internal val MiniState.isWindow: Boolean get() = this == MiniState.FLOAT || isDocked

private const val PAGE_MIN = 360f
internal const val PAIR_GRIP = 26f

internal class MiniBrowserLayout(private val v12: Boolean = false, private val line: Boolean = false) {
    private val margin get() = if (line) 12f else MARGIN
    private enum class Horizontal { LEFT, CENTER, RIGHT }
    private data class FloatOffset(val left: Float, val top: Float)

    var viewport = MiniBounds(0f, 0f, 0f, 0f)
        private set
    var wide = false
        private set
    val hasViewport: Boolean get() = viewport.width > 0f && viewport.height > 0f
    val dockMode: MiniState get() = if (wide) MiniState.DOCK_SIDE else MiniState.DOCK_BOTTOM
    val dragging: Boolean get() = dragBounds != null
    val adjustingDock: Boolean get() = dockPreview != null

    private var floatHorizontal = Horizontal.CENTER
    private var floatAtTop = false
    private var floatSize: Pair<Float, Float>? = null
    private var floatPreset: MiniAction? = MiniAction.SIZE_MEDIUM
    private var floatOffset: FloatOffset? = null
    private var bubbleLeft = false
    private var bubbleY = 0.65f
    private var dragBounds: MiniBounds? = null
    private var bottomFraction = if (line) 0.56f else if (v12) 0.42f else 0.50f
    private var sideFraction = if (v12) 0.38f else 0.40f
    private var dockPreview: Float? = null
    private var pairFraction = .5f
    private var chosenArea: MiniBounds? = null

    // The containing window sets the usable rectangle below the toolbar and beside the tray.
    val pairArea: MiniBounds? get() = chosenArea?.takeIf {
        line && viewport.width >= 840f && it.width >= 2 * PAGE_MIN + PAIR_GRIP && it.height > 0 &&
            it.left >= 0 && it.top >= 0 && it.right <= viewport.right + .5f && it.bottom <= viewport.bottom + .5f
    }

    fun placePair(area: MiniBounds?) {
        if (chosenArea != area) dockPreview = null
        chosenArea = area
    }

    fun pairShare(x: Float): Float {
        val area = pairArea ?: return .5f
        return ((area.right - x - PAIR_GRIP / 2) / (area.width - PAIR_GRIP)).coerceIn(0f, 1f)
    }

    private fun pairSplit(area: MiniBounds): MiniLayoutRequest {
        val usable = area.width - PAIR_GRIP
        val second = (usable * (dockPreview ?: pairFraction)).coerceIn(PAGE_MIN, usable - PAGE_MIN)
        val first = usable - second
        return pageRequest(MiniBounds(area.left + first + PAIR_GRIP, area.top, second, area.height),
            area.copy(width = first), second / usable)
    }
    private var omniboxWorkspace: MiniBounds? = null

    fun setViewport(width: Float, height: Float, wide: Boolean) {
        if (viewport.width != width || this.wide != wide) omniboxWorkspace = null
        if (viewport.width != width || viewport.height != height || this.wide != wide) cancelGestures()
        viewport = MiniBounds(0f, 0f, width, height)
        this.wide = wide
    }

    fun request(state: MiniState?, workspaceKeyboard: Boolean, omnibox: Boolean): MiniLayoutRequest {
        if (!hasViewport || state == null || state == MiniState.FULL) return MiniLayoutRequest(null, viewport)
        if (state == MiniState.BUBBLE) return MiniLayoutRequest(dragBounds ?: bubbleBounds(), viewport)
        if (state == MiniState.FLOAT) return pageRequest(dragBounds ?: floatBounds(), viewport)

        if (state == MiniState.DOCK_SIDE) pairArea?.let { return pairSplit(it) }
        val fraction = dockPreview ?: dockFraction()
        if (workspaceKeyboard && !omnibox) {
            val split = bottomSplit(minOf(if (line) 54f else STRIP_HEIGHT, viewport.height))
            return MiniLayoutRequest(split.first, split.second, dockFraction = fraction, dockCollapsed = true)
        }
        val split = dockSplit(fraction)
        if (!omnibox) return pageRequest(split.first, split.second, fraction)

        val overlay = dockSplit(maxOf(fraction, if (wide) 0.65f else 0.75f)).first
        return pageRequest(overlay, omniboxWorkspace ?: split.second, fraction, omnibox = true)
    }

    fun setOmniboxFocused(focused: Boolean, docked: Boolean) {
        omniboxWorkspace = if (focused && docked) dockSplit(dockFraction()).second else null
    }

    fun previewDock(fraction: Float) {
        dockPreview = fraction.coerceIn(dockSnaps().first(), dockSnaps().last())
    }

    fun snapDock(fraction: Float) {
        if (pairArea != null) {
            pairFraction = fraction.coerceIn(dockSnaps().first(), dockSnaps().last())
            dockPreview = null
            return
        }
        val snapped = dockSnaps().minBy { abs(it - fraction) }
        if (wide) sideFraction = snapped else bottomFraction = snapped
        dockPreview = null
    }

    fun adjustDock(bigger: Boolean) {
        val current = dockFraction()
        val target = if (bigger) dockSnaps().firstOrNull { it > current }
            else dockSnaps().lastOrNull { it < current }
        target?.let(::snapDock)
    }

    fun cancelDockPreview() {
        dockPreview = null
    }

    fun beginDrag(state: MiniState): Boolean {
        if (!hasViewport || state != MiniState.FLOAT && state != MiniState.BUBBLE) return false
        dragBounds = if (state == MiniState.FLOAT) floatBounds() else bubbleBounds()
        return true
    }

    fun dragBy(dx: Float, dy: Float) {
        val bounds = dragBounds ?: return
        dragBounds = constrainPosition(bounds.copy(left = bounds.left + dx, top = bounds.top + dy))
    }

    fun endDrag(state: MiniState, velocityX: Float, velocityY: Float): Boolean {
        val bounds = dragBounds ?: return false
        dragBounds = null
        if (state == MiniState.BUBBLE) {
            positionBubble(bounds, bounds.left + bounds.width / 2 < viewport.width / 2)
            return false
        }

        val projected = velocityX * FLING_PROJECTION_SECONDS
        val hitsEdge = if (velocityX < 0) bounds.left + projected <= 0 else bounds.right + projected >= viewport.width
        if (abs(velocityX) >= MIN_FLING_VELOCITY && abs(velocityX) >= abs(velocityY) && hitsEdge) {
            positionBubble(bounds, velocityX < 0)
            return true
        }

        floatAtTop = bounds.top + bounds.height / 2 < viewport.height / 2
        floatHorizontal = when {
            !wide -> Horizontal.CENTER
            bounds.left + bounds.width / 2 < viewport.width / 2 -> Horizontal.LEFT
            else -> Horizontal.RIGHT
        }
        floatOffset = null
        return false
    }

    fun cancelDrag() {
        dragBounds = null
    }

    fun cancelGestures() {
        cancelDrag()
        cancelDockPreview()
    }

    fun positionBubbleNear(state: MiniState) {
        if (!hasViewport || !state.isWindow) return
        val window = if (state == MiniState.FLOAT) floatBounds() else dockSplit(dockFraction()).first
        positionBubble(window, bubbleLeft)
    }

    fun move(state: MiniState, action: MiniAction) {
        when (state) {
            MiniState.FLOAT -> {
                when (action) {
                    MiniAction.MOVE_TOP -> floatAtTop = true
                    MiniAction.MOVE_BOTTOM -> floatAtTop = false
                    MiniAction.MOVE_LEFT -> floatHorizontal = Horizontal.LEFT
                    MiniAction.MOVE_RIGHT -> floatHorizontal = Horizontal.RIGHT
                    else -> return
                }
                val offset = floatOffset ?: return
                val current = floatBounds()
                val anchor = anchoredFloat(current.width, current.height)
                floatOffset = when (action) {
                    MiniAction.MOVE_TOP, MiniAction.MOVE_BOTTOM -> offset.copy(top = anchor.top)
                    else -> offset.copy(left = anchor.left)
                }
            }
            MiniState.BUBBLE -> when (action) {
                MiniAction.MOVE_TOP -> bubbleY = 0f
                MiniAction.MOVE_BOTTOM -> bubbleY = 1f
                MiniAction.MOVE_LEFT -> bubbleLeft = true
                MiniAction.MOVE_RIGHT -> bubbleLeft = false
                else -> Unit
            }
            else -> Unit
        }
    }

    fun resizeBy(dx: Float, dy: Float) {
        val current = floatBounds()
        val resized = sizedFloat(current.left, current.top, current.width + dx, current.height + dy)
        floatSize = resized.width to resized.height
        if ((v12 || line) && (resized.width != current.width || resized.height != current.height)) floatPreset = null
        floatOffset = FloatOffset(resized.left, resized.top)
    }

    fun quickSize(action: MiniAction) {
        floatSize = when (action) {
            MiniAction.SIZE_SMALL -> MIN_WIDTH to MIN_HEIGHT
            MiniAction.SIZE_MEDIUM -> 400f to (if (line) 396f else if (v12) 356f else 340f)
            MiniAction.SIZE_LARGE -> 520f to 480f
            else -> return
        }
        floatPreset = action
        floatOffset = null
    }

    fun quickDockSize(action: MiniAction) {
        val index = SIZE_ACTIONS.indexOf(action)
        if (index >= 0) snapDock(dockSnaps()[index])
    }

    fun selectedQuickSize(state: MiniState): MiniAction? = when {
        state == MiniState.FLOAT -> floatPreset
        state.isDocked -> SIZE_ACTIONS[dockSnaps().indices.minBy { abs(dockSnaps()[it] - dockFraction()) }]
        else -> null
    }

    private fun dockSnaps() = pairArea?.let { area ->
        val limit = PAGE_MIN / (area.width - PAIR_GRIP)
        listOf(limit, .5f, 1f - limit)
    } ?: if (line && !wide) listOf(0.35f, 0.56f, 0.65f)
        else if (v12) listOf(0.35f, if (wide) 0.38f else 0.42f, 0.65f) else DOCK_SNAPS

    private fun pageRequest(
        bounds: MiniBounds, workspace: MiniBounds, fraction: Float? = null, omnibox: Boolean = false,
    ): MiniLayoutRequest {
        val pageWidth = if (bounds.width < NARROW_WIDTH) NARROW_PAGE_WIDTH else bounds.width
        return MiniLayoutRequest(bounds, workspace, pageWidth, bounds.width / pageWidth, fraction,
            omniboxOverWorkspace = omnibox)
    }

    private fun dockFraction() = if (pairArea != null) pairFraction else if (wide) sideFraction else bottomFraction

    private fun dockSplit(fraction: Float): Pair<MiniBounds, MiniBounds> {
        if (!wide) return bottomSplit(viewport.height * fraction)
        val split = viewport.width * (1 - fraction)
        return MiniBounds(split, 0f, viewport.width - split, viewport.height) to viewport.copy(width = split)
    }

    private fun bottomSplit(height: Float): Pair<MiniBounds, MiniBounds> {
        val split = viewport.height - height
        return MiniBounds(0f, split, viewport.width, height) to viewport.copy(height = split)
    }

    private fun floatBounds(): MiniBounds {
        val (width, height) = floatSize ?: (viewport.width - margin * 2 to
            if (line) 396f else viewport.height * (if (v12) 0.48f else 0.46f))
        return floatOffset?.let { sizedFloat(it.left, it.top, width, height) } ?: anchoredFloat(width, height)
    }

    private fun anchoredFloat(width: Float, height: Float): MiniBounds {
        val sized = sizedFloat(0f, 0f, width, height)
        val freeWidth = viewport.width - sized.width
        val freeHeight = viewport.height - sized.height
        val left = when (floatHorizontal) {
            Horizontal.LEFT -> minOf(margin, freeWidth / 2)
            Horizontal.CENTER -> freeWidth / 2
            Horizontal.RIGHT -> freeWidth - minOf(margin, freeWidth / 2)
        }
        val top = if (floatAtTop) minOf(margin, freeHeight / 2) else freeHeight - minOf(margin, freeHeight / 2)
        return sized.copy(left = left, top = top)
    }

    private fun sizedFloat(left: Float, top: Float, width: Float, height: Float): MiniBounds {
        val minWidth = minOf(MIN_WIDTH, viewport.width)
        val minHeight = minOf(MIN_HEIGHT, viewport.height)
        return constrainPosition(MiniBounds(left, top,
            width.coerceIn(minWidth, maxOf(minWidth, viewport.width - margin * 2)),
            height.coerceIn(minHeight, maxOf(minHeight, viewport.height - margin * 2))))
    }

    private fun constrainPosition(bounds: MiniBounds): MiniBounds = bounds.copy(
        left = bounds.left.coerceIn(0f, maxOf(0f, viewport.width - bounds.width)),
        top = bounds.top.coerceIn(0f, maxOf(0f, viewport.height - bounds.height)),
    )

    private fun positionBubble(bounds: MiniBounds, left: Boolean) {
        bubbleLeft = left
        bubbleY = ((bounds.top + bounds.height / 2) / viewport.height).coerceIn(0f, 1f)
    }

    private fun bubbleBounds(): MiniBounds {
        val size = minOf(BUBBLE_SIZE, viewport.width, viewport.height)
        val horizontalMargin = minOf(BUBBLE_MARGIN, (viewport.width - size) / 2)
        val verticalMargin = minOf(BUBBLE_MARGIN, (viewport.height - size) / 2)
        val left = if (bubbleLeft) horizontalMargin else viewport.width - size - horizontalMargin
        val top = (viewport.height * bubbleY - size / 2).coerceIn(verticalMargin, viewport.height - size - verticalMargin)
        return MiniBounds(left, top, size, size)
    }

    private companion object {
        val SIZE_ACTIONS = listOf(MiniAction.SIZE_SMALL, MiniAction.SIZE_MEDIUM, MiniAction.SIZE_LARGE)
        val DOCK_SNAPS = listOf(0.35f, 0.50f, 0.65f)
        const val MIN_WIDTH = 280f
        const val MIN_HEIGHT = 220f
        const val MARGIN = 16f
        const val STRIP_HEIGHT = 48f
        const val BUBBLE_SIZE = 56f
        const val BUBBLE_MARGIN = 8f
        const val NARROW_WIDTH = 340f
        const val NARROW_PAGE_WIDTH = 360f
        const val MIN_FLING_VELOCITY = 900f
        const val FLING_PROJECTION_SECONDS = 0.18f
    }
}
