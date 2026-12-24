// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniPersonalTabs
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabBadgeProvider
import org.lemma.browser.shell.tabs.TabSessionKind

data class MiniBrowserSnapshot(
    val state: MiniState,
    val layout: MiniLayoutRequest,
    val selectedTabId: String?,
    val tabCount: Int,
    val closed: Boolean,
    val obscured: Boolean,
    val foreground: Boolean,
    val focus: MiniFocus,
    val dragging: Boolean,
    val pageVisible: Boolean,
    val watchAttached: Boolean,
    val canResumeWatch: Boolean,
) {
    val visible: Boolean get() = layout.bounds != null
    val hasTab: Boolean get() = selectedTabId != null
}

internal interface MiniWatchBinding : AutoCloseable {
    fun pause()
    fun resumeFromOwner(): Boolean
}

/** Owns one in-app mini window. Call and observe on the UI thread. */
class MiniBrowserController<S : Any> @JvmOverloads constructor(private val tabs: MiniPersonalTabs<S>, v12: Boolean = false, private val line: Boolean = false) : TabBadgeProvider {
    private val geometry = MiniBrowserLayout(v12, line)
    private val observers = linkedSetOf<(MiniBrowserSnapshot) -> Unit>()
    private var state = MiniState.BUBBLE
    private var restoreState = MiniState.DOCK_BOTTOM
    private var fullTabId: String? = null
    private var closed = true
    private var obscured = false
    private var appVisible = true
    private var phoneLocked = false
    private var viewAttached = true
    private var workspaceKeyboard = false
    private var omniboxFocused = false
    private var focus = MiniFocus.WORKSPACE
    private var pageVisible = false
    private var watch: MiniWatchBinding? = null
    private var watchToken: Any? = null

    var snapshot: MiniBrowserSnapshot = currentSnapshot()
        private set

    val selectedTab: MiniPersonalTab<S>? get() = tabs.selected.takeUnless { state == MiniState.FULL }
    val miniTabs: List<MiniPersonalTab<S>> get() = tabs.tabs
    private val foreground: Boolean get() = appVisible && !phoneLocked
    private val localOpen: Boolean get() = state != MiniState.FULL && !closed && tabs.selected != null
    private val localVisible: Boolean get() = localOpen && foreground && viewAttached && !obscured
    private val pageExpected: Boolean get() = localVisible && state.isWindow && geometry.hasViewport &&
        (!state.isDocked || !workspaceKeyboard || omniboxFocused)
    private val canWatch: Boolean get() = pageVisible && pageExpected &&
        !geometry.dragging && !geometry.adjustingDock && !workspaceKeyboard && !omniboxFocused

    fun observe(observer: (MiniBrowserSnapshot) -> Unit): AutoCloseable {
        observers += observer
        observer(snapshot)
        return AutoCloseable { observers -= observer }
    }

    /** A Private opener stays in the host's Private browser even if given a Personal tab handle. */
    fun openTab(
        tab: MiniPersonalTab<S>, mode: MiniState? = null, origin: TabSessionKind = TabSessionKind.PERSONAL,
    ): MiniTabOpenResult<S> {
        if (origin != TabSessionKind.PERSONAL) return MiniTabOpenResult.Refused(origin)
        val kind = tabs.sessionKind(tab)
        if (kind != TabSessionKind.PERSONAL) return MiniTabOpenResult.Refused(kind)
        require(mode != MiniState.FULL) { "Open a full-only tab using the host's full browser" }
        try {
            if (tabs.selected?.session !== tab.session) detachWatchBinding()
            val result = tabs.open(tab)
            if (result is MiniTabOpenResult.Opened) {
                showLocal(mode ?: if (localOpen) state else geometry.dockMode)
                pauseWatch()
            }
            return result
        } finally {
            publish()
        }
    }

    fun selectTab(id: String): Boolean {
        if (!localOpen || tabs.tabs.none { it.id == id }) return false
        try {
            if (tabs.selected?.id != id) detachWatchBinding()
            return tabs.select(id)
        } finally {
            publish()
        }
    }

    override fun hasWindowBadge(tabId: String): Boolean = tabs.hasWindowBadge(tabId)

    /** The ordinary tab owner needs this session to display it or finish closing it. */
    fun returnTabToFull(id: String): MiniPersonalTab<S>? {
        if (!tabs.hasWindowBadge(id)) return null
        val wasSelected = tabs.selected?.id == id
        val wasOpen = localOpen
        try {
            if (wasSelected) detachWatchBinding()
            val tab = tabs.moveToFull(id)
            if (wasSelected) {
                resetInteraction()
                val next = tabs.tabs.lastOrNull()
                if (wasOpen && next != null) {
                    tabs.select(next.id)
                } else {
                    state = MiniState.BUBBLE
                    closed = true
                }
            }
            return tab
        } finally {
            publish()
        }
    }

    /** The returned tab is already attached to its original full view. The host displays it. */
    fun show(mode: MiniState): MiniPersonalTab<S>? {
        if (mode != MiniState.FULL) {
            if (tabs.selected == null) {
                val next = tabs.tabs.lastOrNull { it.fullView.session === it.session } ?: return null
                tabs.select(next.id)
            }
            showLocal(mode)
            pauseWatch()
            publish()
            return null
        }
        val selected = selectedTab ?: return null
        try {
            detachWatchBinding()
            val moved = tabs.moveToFull(selected.id) ?: return null
            resetInteraction()
            state = MiniState.FULL
            fullTabId = moved.id
            closed = false
            return moved
        } finally {
            publish()
        }
    }

    fun perform(action: MiniAction): MiniPersonalTab<S>? {
        if (!localOpen && action != MiniAction.RESTORE) return null
        when (action) {
            MiniAction.RESTORE -> if (state == MiniState.BUBBLE) return show(restoreState)
            MiniAction.EXPAND -> return when (state) {
                MiniState.FLOAT -> show(geometry.dockMode)
                MiniState.DOCK_BOTTOM, MiniState.DOCK_SIDE -> show(MiniState.FULL)
                MiniState.BUBBLE -> show(restoreState)
                MiniState.FULL -> null
            }
            MiniAction.CLOSE -> {
                showLocal(MiniState.BUBBLE)
                closed = true
            }
            MiniAction.DOCK -> return show(if (state.isDocked) MiniState.FLOAT else geometry.dockMode)
            MiniAction.MINIMISE -> return show(MiniState.BUBBLE)
            MiniAction.FULL_SCREEN -> return show(MiniState.FULL)
            MiniAction.MOVE_TOP, MiniAction.MOVE_BOTTOM, MiniAction.MOVE_LEFT, MiniAction.MOVE_RIGHT ->
                geometry.move(state, action)
            MiniAction.MAKE_BIGGER, MiniAction.MAKE_SMALLER -> {
                val bigger = action == MiniAction.MAKE_BIGGER
                if (state == MiniState.FLOAT) {
                    val delta = if (bigger) 48f else -48f
                    geometry.resizeBy(delta, delta)
                } else if (state.isDocked) geometry.adjustDock(bigger)
            }
            MiniAction.SIZE_SMALL, MiniAction.SIZE_MEDIUM, MiniAction.SIZE_LARGE -> when (state) {
                MiniState.FLOAT -> geometry.quickSize(action)
                MiniState.DOCK_BOTTOM, MiniState.DOCK_SIDE -> geometry.quickDockSize(action)
                else -> Unit
            }
        }
        pauseWatch()
        publish()
        return null
    }

    internal fun selectedQuickSize(): MiniAction? = geometry.selectedQuickSize(state)

    fun onShortcut(shortcut: MiniShortcut): Boolean {
        if (tabs.selected == null || state == MiniState.FULL || !foreground || obscured || !viewAttached) return false
        return when (shortcut) {
            MiniShortcut.TOGGLE -> {
                if (closed) show(MiniState.BUBBLE) else perform(MiniAction.CLOSE)
                true
            }
            MiniShortcut.SWAP_FOCUS -> {
                if (!localVisible || !state.isWindow || snapshot.layout.dockCollapsed) false
                else {
                    setFocus(if (focus == MiniFocus.WORKSPACE) MiniFocus.BROWSER else MiniFocus.WORKSPACE)
                    true
                }
            }
            MiniShortcut.ESCAPE -> {
                if (!localVisible || !state.isWindow) false
                else {
                    perform(MiniAction.MINIMISE)
                    true
                }
            }
        }
    }

    fun setFocus(target: MiniFocus) {
        if (target == focus || target == MiniFocus.BROWSER &&
            (!localVisible || !state.isWindow || snapshot.layout.dockCollapsed)) return
        focus = target
        if (target == MiniFocus.WORKSPACE) clearOmniboxFocus()
        pauseWatch()
        publish()
    }

    private var pairedId: String? = null
    internal val pairing get() = pairedId != null && pairedId == selectedTab?.id
    internal val paired get() = pairing && state == MiniState.DOCK_SIDE && geometry.pairArea != null

    /** Keep exactly the selected Personal session. A resize changes only its bounds. */
    internal fun pairWithPage(id: String, area: MiniBounds): Boolean {
        if (!line || !localVisible || selectedTab?.id != id || state == MiniState.FULL) return false
        geometry.placePair(area)
        if (geometry.pairArea == null) {
            geometry.placePair(null)
            return false
        }
        resetInteraction()
        pairedId = id
        state = MiniState.DOCK_SIDE
        pauseWatch()
        publish()
        return true
    }

    internal fun resizePair(area: MiniBounds?) {
        if (!pairing) return
        geometry.placePair(area)
        state = if (geometry.pairArea != null) MiniState.DOCK_SIDE else MiniState.FLOAT
        publish()
    }

    internal fun pairShare(x: Float): Float = geometry.pairShare(x)

    private fun forgetPair() {
        pairedId = null
        geometry.placePair(null)
    }

    fun setViewport(width: Float, height: Float, wide: Boolean) {
        require(width.isFinite() && height.isFinite() && width >= 0f && height >= 0f)
        geometry.setViewport(width, height, wide)
        if (pairing) state = if (geometry.pairArea != null) MiniState.DOCK_SIDE else MiniState.FLOAT
        else if (state.isDocked) state = geometry.dockMode
        if (!geometry.hasViewport) pauseWatch()
        publish()
    }

    fun setWorkspaceKeyboardVisible(visible: Boolean) {
        if (workspaceKeyboard == visible) return
        workspaceKeyboard = visible
        if (visible) {
            geometry.cancelDockPreview()
            if (state.isDocked && !omniboxFocused) focus = MiniFocus.WORKSPACE
            pauseWatch()
        }
        publish()
    }

    fun setOmniboxFocused(focused: Boolean) {
        if (omniboxFocused == focused || focused && (!localVisible || !state.isWindow)) return
        omniboxFocused = focused
        geometry.setOmniboxFocused(focused, state.isDocked)
        if (focused) {
            focus = MiniFocus.BROWSER
            pauseWatch()
        } else if (state.isDocked && workspaceKeyboard) focus = MiniFocus.WORKSPACE
        publish()
    }

    fun beginDrag() {
        if (!localVisible || !geometry.beginDrag(state)) return
        pauseWatch()
        publish()
    }

    fun dragBy(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        geometry.dragBy(dx, dy)
        publish()
    }

    fun endDrag(velocityX: Float = 0f, velocityY: Float = 0f, closeTarget: Boolean = false) {
        if (!geometry.dragging) return
        if (closeTarget) {
            perform(MiniAction.CLOSE)
            return
        }
        val minimise = geometry.endDrag(state, velocityX, velocityY)
        if (minimise) {
            resetInteraction()
            state = MiniState.BUBBLE
        }
        publish()
    }

    fun cancelDrag() {
        geometry.cancelDrag()
        publish()
    }

    fun resizeBy(dx: Float, dy: Float) {
        if (!localVisible || state != MiniState.FLOAT || !dx.isFinite() || !dy.isFinite()) return
        geometry.resizeBy(dx, dy)
        pauseWatch()
        publish()
    }

    fun previewDock(fraction: Float) {
        if (!canAdjustDock(fraction)) return
        geometry.previewDock(fraction)
        pauseWatch()
        publish()
    }

    fun snapDock(fraction: Float) {
        if (!canAdjustDock(fraction)) return
        geometry.snapDock(fraction)
        pauseWatch()
        publish()
    }

    fun cancelDockPreview() {
        geometry.cancelDockPreview()
        publish()
    }

    fun setObscured(obscured: Boolean) {
        if (this.obscured == obscured) return
        this.obscured = obscured
        if (obscured) {
            resetInteraction()
            pauseWatch()
        }
        publish()
    }

    fun setAppVisible(visible: Boolean) {
        if (appVisible == visible) return
        appVisible = visible
        if (!visible) enterBackground()
        publish()
    }

    /** Android owns the visible pixels. Keep the window position without publishing a
     *  minimisation to the workspace, which would put this page beside its bar instead. */
    internal fun enterSystemWindow() {
        if (!appVisible || !state.isWindow || !localVisible) return
        appVisible = false
        enterBackground(keepWindow = true)
        publish()
    }

    fun setPhoneLocked(locked: Boolean) {
        if (phoneLocked == locked) return
        phoneLocked = locked
        if (locked) enterBackground()
        publish()
    }

    fun setViewAttached(attached: Boolean) {
        if (viewAttached == attached) return
        viewAttached = attached
        if (!attached) {
            resetInteraction()
            pauseWatch()
        }
        publish()
    }

    /** Report whether the selected Gecko page has visible pixels after layout. */
    fun setPageVisible(visible: Boolean) {
        val actual = visible && pageExpected
        if (actual == pageVisible) return
        pageVisible = actual
        if (!actual) pauseWatch()
        publish()
    }

    fun onOwnerInput() = pauseWatch()

    fun resumeWatchFromOwner(): Boolean = canWatch && watch?.resumeFromOwner() == true

    fun pauseWatch() {
        watch?.pause()
    }

    fun detachWatch() {
        try {
            detachWatchBinding()
        } finally {
            publish()
        }
    }

    internal fun <W : MiniWatchBinding> attachWatch(create: (() -> Boolean) -> W): W {
        val session = checkNotNull(selectedTab) { "Select a mini tab before attaching Watch" }.session
        val token = Any()
        try {
            detachWatchBinding()
            val binding = create { watchToken === token && tabs.selected?.session === session && canWatch }
            watch = binding
            watchToken = token
            return binding
        } finally {
            publish()
        }
    }

    /** Announces a full-browser Drive task to the host without adding it to mini membership. */
    fun handOffToFullDrive(taskId: String): HandOffToFullDrive {
        require(taskId.isNotBlank())
        pauseWatch()
        return HandOffToFullDrive(taskId)
    }

    /** Use when destroying the kit or reseating its sessions. Window Close retains membership. */
    fun returnTabsToFull(): List<MiniPersonalTab<S>> {
        try {
            detachWatchBinding()
            val returned = tabs.returnAllToFull()
            resetInteraction()
            state = MiniState.BUBBLE
            fullTabId = null
            closed = true
            return returned
        } finally {
            publish()
        }
    }

    private fun showLocal(mode: MiniState) {
        forgetPair()
        val target = if (mode.isDocked) geometry.dockMode else mode
        if (target.isWindow) restoreState = target
        val next = if (!foreground) MiniState.BUBBLE else target
        if (next == MiniState.BUBBLE && state.isWindow) geometry.positionBubbleNear(state)
        if (next != state || closed) resetInteraction()
        state = next
        fullTabId = null
        closed = false
    }

    private fun enterBackground(keepWindow: Boolean = false) {
        workspaceKeyboard = false
        if (state.isWindow && !keepWindow) {
            geometry.positionBubbleNear(state)
            state = MiniState.BUBBLE
        }
        resetInteraction()
        pauseWatch()
    }

    private fun resetInteraction() {
        geometry.cancelGestures()
        clearOmniboxFocus()
        focus = MiniFocus.WORKSPACE
    }

    private fun clearOmniboxFocus() {
        omniboxFocused = false
        geometry.setOmniboxFocused(false, false)
    }

    private fun canAdjustDock(fraction: Float) = localVisible && state.isDocked && !workspaceKeyboard &&
        !omniboxFocused && fraction.isFinite()

    private fun detachWatchBinding() {
        val old = watch ?: return
        watch = null
        watchToken = null
        try {
            old.pause()
        } finally {
            old.close()
        }
    }

    private fun currentSnapshot() = MiniBrowserSnapshot(
        state = state,
        layout = geometry.request(state.takeIf { localVisible }, workspaceKeyboard, omniboxFocused),
        selectedTabId = if (state == MiniState.FULL) fullTabId else tabs.selected?.id,
        tabCount = tabs.tabs.size,
        closed = closed,
        obscured = obscured,
        foreground = foreground,
        focus = focus,
        dragging = geometry.dragging,
        pageVisible = pageVisible && pageExpected,
        watchAttached = watch != null,
        canResumeWatch = canWatch && watch != null,
    )

    private fun publish() {
        if (pairedId != null && (!pairing || !state.isWindow || !localOpen)) forgetPair()
        var next = currentSnapshot()
        if (pageVisible && (!pageExpected || next.selectedTabId != snapshot.selectedTabId ||
                next.layout.bounds != snapshot.layout.bounds)) {
            pageVisible = false
            pauseWatch()
            next = currentSnapshot()
        }
        if (next == snapshot) return
        snapshot = next
        for (observer in observers.toList()) {
            if (snapshot !== next) return
            observer(next)
        }
    }
}
