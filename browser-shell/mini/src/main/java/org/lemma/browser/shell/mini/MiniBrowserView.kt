// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.lemma.browser.agent.watch.WatchGeckoView
import org.lemma.browser.core.ManualTabIcons
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabBadge
import org.lemma.browser.shell.TabBadgeProvider
import org.lemma.browser.shell.TabFaviconCache
import org.lemma.browser.shell.chrome.BrowserFailure
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.browserErrorPage
import org.lemma.browser.shell.features.BrowserFullscreen
import org.lemma.browser.shell.features.BrowserPictureInPicture
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.OmniboxHostHooks
import org.lemma.browser.shell.omnibox.OmniboxOverlay
import org.lemma.browser.shell.omnibox.OmniboxTab
import org.lemma.browser.shell.startIconReader
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoPersonalTabs
import org.lemma.browser.shell.tabs.geckoTabSessionKind
import org.lemma.browser.shell.webAddress
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import kotlin.math.roundToInt

/**
 * Native layer for the host's usable workspace. Uncovered touches continue to its siblings.
 * Mount one instance per host and keep the original full views alive until [close].
 */
class MiniBrowserView(
    private val activity: Activity,
    private val host: MiniBrowserHost,
    private val omnibox: MiniOmnibox? = null,
    private val companion: MiniCompanion? = null,
) : FrameLayout(activity), AutoCloseable {
    val geckoView = WatchGeckoView(activity).apply {
        setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
        isSaveFromParentEnabled = false
    }
    private val colors = MiniColors(activity)
    // The menu button stays in the row built by buildChrome, even when the preference changes.
    private val mountedV12 = colors.palette != null
    val controller = MiniBrowserController(geckoPersonalTabs(geckoView), mountedV12, colors.line)

    private val density get() = resources.displayMetrics.density
    private val menus = MiniMenus(activity, colors)
    private val fullscreen = BrowserFullscreen(activity, privateMode = false)
    private val favicons = TabFaviconCache()
    private val bindings = linkedMapOf<String, MiniTabBinding>()
    private val chromePreferences = BrowserChromePreferences(activity)
    private val windowBadge = TabBadgeProvider { id ->
        if (controller.hasWindowBadge(id)) TabBadge(context.getString(R.string.mini_window_badge)) else null
    }
    private var tabSwitcher: ManualTabView? = null
    private var alongsideOwner: ManualTabView? = null
    private var lastPairArea: MiniBounds? = null
    private var badgeTabIds = emptySet<String>()
    private var selectedId: String? = null
    private val selected get() = selectedId?.let(bindings::get)
    private var closed = false
    private var reducedMotion = false
    private var wideOverride: Boolean? = null
    private var locked = false
    private var pip = false
    private var pipRequested = false
    private val placement = MiniPagePlacement()
    private var linePipEntry: Any? = null
    private val inPip get() = pip || pipRequested
    private var animateNextPlacement = false
    private var lastLayout: MiniLayoutRequest? = null
    private var lastPage: MiniTabPresentation? = null
    private var lastPageId: String? = null
    private var sourceFocus = MiniFocus.WORKSPACE
    private var addressOverlay: AutoCloseable? = null
    private var openingAddress = false
    private var find: MiniFindPanel? = null
    private var companionView: View? = null
    private var download: Pair<MiniDownloads, DownloadRecord>? = null
    private var errorPage: Pair<BrowserFailure, View>? = null

    private val card = FrameLayout(activity).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.mini_browser)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) accessibilityPaneTitle = contentDescription
        isFocusableInTouchMode = true
    }
    private val column = object : LinearLayout(activity) {
        init { orientation = VERTICAL }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measureDockCompanion(widthMeasureSpec, heightMeasureSpec)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val title = FrameLayout(activity)
    private val lineDockGrip = FrameLayout(activity).apply {
        setBackgroundColor(colors.chrome)
        visibility = GONE
        addView(View(activity).apply { background = activity.lineShape(LineFill.handleDark, 3) },
            LayoutParams(activity.lineDp(52), activity.lineDp(6), Gravity.CENTER))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val titleRow = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private val favicon = MiniFavicon(activity, colors)
    private val grip = activity.lineIcon(Signs.drawable.line_icon_grip, 22, LineWords.raisedQuiet)
    private val titleText = text(colors.ink, 14f)
    private val tabsButton = text(colors.ink, 14f).apply {
        gravity = Gravity.CENTER
        background = colors.ripple(context)
        isFocusable = true
        setOnClickListener { showTabs(it) }
    }
    private val expand = button(MiniSymbol.EXPAND, R.string.mini_expand) { perform(MiniAction.EXPAND) }.apply {
        id = R.id.mini_expand
    }
    private val close = button(MiniSymbol.CLOSE, R.string.mini_close) { perform(MiniAction.CLOSE) }.apply {
        id = R.id.mini_close
    }
    private val back = button(MiniSymbol.BACK, R.string.mini_back) { selected?.session?.goBack(true) }
    private val reload = button(MiniSymbol.RELOAD, R.string.reload_page) { selected?.retry() }
    private val address = text(colors.ink, 14f).apply {
        id = R.id.browser_address
        minWidth = context.miniPx(TARGET)
        setPadding(if (mountedV12) 0 else context.miniPx(8), 0, if (mountedV12) 0 else context.miniPx(8), 0)
        background = if (mountedV12) colors.ripple(context) else colors.ripple(context, colors.sunk, 24)
        isFocusable = true
        setOnClickListener { openAddress() }
        if (colors.line) lineAppearance(LineType(17f, 24f, 600), LineWords.white)
    }
    private val askButton = button(MiniSymbol.ASK, R.string.mini_ask, colors.ai, ::showAsk)
    private val menu = button(MiniSymbol.MENU, R.string.page_menu, run = ::showMenu)
    private val toolbar = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private val divider = FrameLayout(activity).apply {
        contentDescription = context.getString(R.string.mini_split)
        background = if (mountedV12) colors.ripple(context, android.graphics.Color.TRANSPARENT, 24) else colors.ripple(context, colors.surface, 24)
        isFocusable = true
        setOnClickListener { showSizes(this, split = true) }
    }
    private val dividerGrip = View(activity).apply {
        background = context.miniBackground(colors.secondary, 3)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val dividerTrack = View(activity).apply {
        setBackgroundColor(colors.border)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val resize = button(MiniSymbol.RESIZE, R.string.mini_resize,
        if (colors.line) colors.ink else colors.secondary, ::showResizeSizes)
    private val loadProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = android.content.res.ColorStateList.valueOf(colors.progress)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val pageArea = FrameLayout(activity)
    private val pageFrame = MiniPageFrame(activity) {
        // A virtual Gecko node can be activated without Android dispatching a touch DOWN to its view.
        if (hasWindowFocus() && canInteractWithPage(controller.selectedTab?.session)) {
            controller.setFocus(MiniFocus.BROWSER)
            if (!geckoView.isFocused) geckoView.requestFocus()
        }
    }
    private val visiblePageBounds = Rect()
    private val checkPageVisibility = ViewTreeObserver.OnPreDrawListener {
        updatePageVisibility()
        updatePair()
        true
    }
    private val findSlot = FrameLayout(activity)
    private val dockCompanion = FrameLayout(activity)
    private val floatCompanion = FrameLayout(activity).apply {
        background = context.miniBackground(colors.surface, 12, colors.border)
        clipToOutline = true
        elevation = context.miniPx(4).toFloat()
        // #58: the card is drawn only when a companion sits below a floating window; never as a blank panel.
        visibility = GONE
    }
    private val addressSlot = FrameLayout(activity).apply { visibility = GONE }
    private val bubble = MiniBubble(activity, colors).apply { id = R.id.mini_bubble }
    private val closeTarget = FrameLayout(activity).apply {
        id = R.id.mini_drop_target
        elevation = context.miniPx(12).toFloat()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val closeIcon = android.widget.ImageView(context).apply {
            setImageDrawable(MiniIcon(context, MiniSymbol.CLOSE, colors.danger))
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = context.miniBackground(colors.surface, 28, colors.danger)
        }
        addView(closeIcon, LayoutParams(context.miniPx(56), context.miniPx(56), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        addView(text(colors.danger, 13f).apply {
            setText(R.string.mini_drop_to_close)
            gravity = Gravity.CENTER
        }, LayoutParams(MATCH_PARENT, context.miniPx(24), Gravity.BOTTOM))
    }
    private val snackbar = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = context.miniBackground(colors.ink, 8)
        elevation = context.miniPx(4).toFloat()
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val hideDownload = Runnable {
        download = null
        snackbar.visibility = GONE
    }
    private val finishPipRequest = Runnable {
        if (pipRequested) onPictureInPictureModeChanged(activity.isInPictureInPictureMode)
    }
    private val gestures = MiniGestures(
        ViewConfiguration.get(activity), ::beginGesture, ::moveGesture, ::finishGesture, ::cancelGesture,
    )
    private val observer: AutoCloseable

    init {
        isSaveFromParentEnabled = false
        clipChildren = true
        controller.setViewAttached(false)
        buildChrome()
        observer = controller.observe(::render)
    }

    @JvmOverloads
    fun openLink(address: String, mode: MiniState? = null, origin: TabSessionKind = TabSessionKind.PERSONAL): MiniLinkResult {
        if (closed) return MiniLinkResult.Unavailable
        val checked = webAddress(address)?.toASCIIString() ?: return MiniLinkResult.InvalidAddress
        when (origin) {
            TabSessionKind.PRIVATE -> {
                host.openPrivateLink(checked)
                return MiniLinkResult.Private
            }
            TabSessionKind.PERSONAL -> Unit
            else -> return MiniLinkResult.Refused(origin)
        }
        if (mode != MiniState.FULL) {
            startIconReader({ ManualTabIcons.install(activity, privateMode = false) }, {})
        }
        val tab = host.createPersonalTab(checked) ?: return MiniLinkResult.Unavailable
        if (mode == MiniState.FULL) {
            val kind = geckoTabSessionKind(tab.session)
            if (kind != TabSessionKind.PERSONAL) return MiniLinkResult.Refused(kind)
            host.openInFull(tab)
        } else {
            val result = openTab(tab, mode)
            if (result is MiniTabOpenResult.Refused) return MiniLinkResult.Refused(result.kind)
            val binding = bindings[tab.id]
            if (binding != null && binding.page.address.isBlank()) {
                binding.update(binding.page.copy(address = checked, loading = true))
            }
        }
        return MiniLinkResult.Personal(tab.id)
    }

    @JvmOverloads
    fun openTab(
        tab: MiniPersonalTab<GeckoSession>,
        mode: MiniState? = null,
        origin: TabSessionKind = TabSessionKind.PERSONAL,
    ): MiniTabOpenResult<GeckoSession> {
        check(!closed) { "The mini browser is closed" }
        return controller.openTab(tab, mode, origin).also { result ->
            if (result is MiniTabOpenResult.Opened) result.evicted?.let(host::onMiniTabEvicted)
        }
    }

    fun show(mode: MiniState) {
        controller.show(mode)?.let(host::openInFull)
    }

    /** Connects the card badges and returns sessions when the full tab owner needs them. */
    fun bindTabSwitcher(tabs: ManualTabView?) {
        if (closed || tabSwitcher === tabs) return
        val previous = tabSwitcher
        if (previous != null) {
            controller.returnTabsToFull()
            if (tabSwitcher !== previous) return
            previous.unbindMiniTabs(windowBadge)
            tabSwitcher = null
        }
        tabs?.bindMiniTabs(
            windowBadge,
            returnTab = { controller.returnTabToFull(it) },
            detach = { bindTabSwitcher(null) },
        )
        tabSwitcher = tabs
        bindSideBySide(tabs)
    }

    /** Only an existing visible Personal window in this Activity may share its toolbar. */
    fun bindSideBySide(owner: ManualTabView?) {
        if (owner === alongsideOwner || (owner != null && (closed || !colors.line || owner.context !== activity))) return
        val previous = alongsideOwner
        alongsideOwner = null
        lastPairArea = null
        if (controller.pairing && !closed) controller.show(MiniState.FLOAT)
        previous?.clearSideOwner(this)
        if (owner != null && owner.connectSideOwner(this)) alongsideOwner = owner
        updatePair()
    }

    private fun updatePair() {
        val owner = alongsideOwner ?: return
        val tab = controller.selectedTab
        val current = tab?.takeIf {
            !closed && !inPip && chromePreferences.lineLook && !locked && !controller.snapshot.closed &&
                it.session === geckoView.session && it.session.isOpen && geckoTabSessionKind(it.session) == TabSessionKind.PERSONAL
        }
        val area = current?.let { owner.pairArea(this, it.id) }
        if (controller.pairing && lastPairArea != area) {
            lastPairArea = area
            controller.resizePair(area)
        }
        val visible = current != null && controller.paired && controller.snapshot.visible && area != null
        val reserved = if (visible) checkNotNull(area).right - controller.snapshot.layout.workspaceBounds.right else 0f
        val focused = visible && controller.snapshot.focus == MiniFocus.BROWSER
        owner.placeBeside(this, if (visible) current?.id else null, (reserved * density).roundToInt(),
            canPair = current != null && controller.snapshot.visible && (visible || owner.acceptsSide(this, current.id)),
            focused = if (focused) selected?.let { SidePage(it.page, it.canGoForward, it.failure != null) } else null)
    }

    internal fun chooseBeside(owner: ManualTabView) {
        if (owner !== alongsideOwner || !isInteractive() || inPip || !chromePreferences.lineLook) return
        if (controller.pairing) {
            controller.show(MiniState.BUBBLE)
            updatePair()
            return
        }
        val tab = controller.selectedTab ?: return
        if (!owner.acceptsSide(this, tab.id) || tab.session !== geckoView.session || !tab.session.isOpen ||
            geckoTabSessionKind(tab.session) != TabSessionKind.PERSONAL) return
        val area = owner.pairArea(this, tab.id) ?: return
        if (controller.pairWithPage(tab.id, area)) {
            lastPairArea = area
            updatePair()
        }
    }

    internal fun focusOtherPage() {
        if (controller.paired) controller.setFocus(MiniFocus.WORKSPACE)
        updatePair()
    }

    internal fun sideAction(action: SideAction) {
        if (!controller.paired || controller.snapshot.focus != MiniFocus.BROWSER || !isInteractivePage()) return
        val tab = selected ?: return
        if (tab.session !== geckoView.session || !tab.session.isOpen || geckoTabSessionKind(tab.session) != TabSessionKind.PERSONAL) return
        controller.onOwnerInput()
        when (action) {
            SideAction.EDIT -> openAddress()
            SideAction.BACK -> if (tab.page.canGoBack != false) tab.session.goBack(true)
            SideAction.FORWARD -> if (tab.canGoForward) tab.session.goForward(true)
            SideAction.RELOAD -> if (tab.page.loading) tab.session.stop() else tab.retry()
            SideAction.MENU -> showMenu()
            SideAction.SHARE -> share()
        }
    }

    fun setObscured(obscured: Boolean) = controller.setObscured(obscured)
    fun setWorkspaceKeyboardVisible(visible: Boolean) = controller.setWorkspaceKeyboardVisible(visible)
    fun setAppVisible(visible: Boolean) {
        if (!visible && inPip && placement.showing(lineDocument())) controller.enterSystemWindow()
        else controller.setAppVisible(visible)
    }

    fun setPhoneLocked(locked: Boolean) {
        this.locked = locked
        controller.setPhoneLocked(locked)
        if (inPip) render(controller.snapshot)
    }

    fun setWideLayout(wide: Boolean?) {
        wideOverride = wide
        updateViewport()
    }

    fun setReducedMotion(reduced: Boolean) {
        reducedMotion = reduced
        if (reduced) listOf(card, bubble).forEach { view ->
            view.animate().cancel()
            view.translationX = 0f
            view.translationY = 0f
        }
    }

    fun updateTabPresentation(tabId: String, presentation: MiniTabPresentation) {
        bindings[tabId]?.update(presentation)
    }

    /** The host may supply playback state for inline video through its existing media observer. */
    fun updateTabPlayback(tabId: String, media: MediaSession?, state: MiniPlaybackState) {
        bindings[tabId]?.updateInlinePlayback(media, state)
    }

    fun letClaudeDrive(taskId: String): HandOffToFullDrive =
        controller.handOffToFullDrive(taskId).also { host.openFullDrive?.invoke(it) }

    /** Call from the Activity before the host becomes invisible. */
    fun onHostUserLeaveHint() {
        val snapshot = controller.snapshot
        val playback = selected?.playbackState ?: MiniPlaybackState()
        if (colors.line) {
            val tab = selected
            if (!inPip && tab != null && placement.enter(lineDocument(), fullscreen.supportsPictureInPicture,
                    snapshot.pageVisible && canInteractWithPage(tab.session))) {
                pinDocument(tab)
            }
        } else if (!closed && snapshot.foreground && snapshot.visible && !inPip && fullscreen.supportsPictureInPicture &&
            miniPictureInPictureAllowed(playback, selected != null, snapshot.obscured, locked)
        ) {
            pipRequested = true
            controller.pauseWatch()
            host.onMiniPictureInPictureChanged(true)
            render(controller.snapshot)
            fullscreen.enterPictureInPicture()
            postDelayed(finishPipRequest, PIP_CALLBACK_TIMEOUT_MS)
        }
        setAppVisible(false)
    }

    private fun lineDocument(): Any? {
        if (!colors.line || closed || !isAttachedToWindow || activity.isFinishing || activity.isDestroyed) return null
        val tab = selected ?: return null
        val snapshot = controller.snapshot
        return miniPlacementDocument(tab.documentToken, geckoTabSessionKind(tab.session), chromePreferences.lineLook,
            locked, snapshot.obscured, !snapshot.closed && snapshot.state.isWindow &&
                tab.session.isOpen && tab.session === geckoView.session &&
                tab.session === controller.selectedTab?.session && tab.failure == null)
    }

    private fun pinDocument(tab: MiniTabBinding) {
        val entry = Any()
        linePipEntry = entry
        pipRequested = true
        controller.pauseWatch()
        host.onMiniPictureInPictureChanged(true)
        render(controller.snapshot)
        // Recheck the selection after the host hides its other content.
        val entered = placement.showing(lineDocument()) && selected === tab &&
            BrowserPictureInPicture.enterMini(activity, geckoView, tab.session) {
                if (linePipEntry === entry) onPictureInPictureModeChanged(false)
            }
        if (!entered) {
            onPictureInPictureModeChanged(false)
            Toast.makeText(activity, R.string.browser_pip_unavailable, Toast.LENGTH_SHORT).show()
        } else if (pipRequested) postDelayed(finishPipRequest, PIP_CALLBACK_TIMEOUT_MS)
    }

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        if (closed) return
        val before = inPip
        removeCallbacks(finishPipRequest)
        pipRequested = false
        pip = enabled
        if (enabled) setAppVisible(false)
        else {
            linePipEntry = null
            placement.returned(lineDocument())
        }
        if (before != inPip) host.onMiniPictureInPictureChanged(inPip)
        render(controller.snapshot)
    }

    /** The Activity can dispatch these shortcuts before its workspace or embedded IME consumes them. */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (closed || inPip || event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return false
        val shortcut = when {
            event.isCtrlPressed && event.isShiftPressed && event.keyCode == KeyEvent.KEYCODE_M -> MiniShortcut.TOGGLE
            event.isCtrlPressed && event.isShiftPressed && event.keyCode == KeyEvent.KEYCODE_F -> MiniShortcut.SWAP_FOCUS
            event.keyCode == KeyEvent.KEYCODE_ESCAPE -> MiniShortcut.ESCAPE
            else -> return false
        }
        if (!controller.onShortcut(shortcut)) return false
        if (shortcut == MiniShortcut.SWAP_FOCUS && controller.snapshot.focus == MiniFocus.BROWSER) {
            card.requestFocus()
            address.takeIf { it.isEnabled }?.requestFocus()
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (handleKeyEvent(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN && isInteractive()) controller.onOwnerInput()
        return isInteractive() && super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!isInteractive()) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            controller.onOwnerInput()
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !controller.snapshot.layout.dockCollapsed) {
            val inside = card.contains(event.x, event.y) || floatCompanion.contains(event.x, event.y)
            val work = controller.snapshot.layout.workspaceBounds
            val page = event.x / density in work.left..work.right && event.y / density in work.top..work.bottom
            // Toolbar input must still address the last page touched.
            if (!controller.paired || inside || page) {
                controller.setFocus(if (inside) MiniFocus.BROWSER else MiniFocus.WORKSPACE)
                updatePair()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gestures.startTracking(gestureAt(event.x, event.y), event)
            return false
        }
        return gestures.shouldIntercept(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouch(event)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!closed) {
            viewTreeObserver.addOnPreDrawListener(checkPageVisibility)
            controller.setViewAttached(true)
        }
    }

    override fun onDetachedFromWindow() {
        removePageVisibilityListener()
        controller.setViewAttached(false)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE && isAttachedToWindow) {
            gestures.reset()
            controller.setPageVisible(false)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && isAttachedToWindow) {
            gestures.reset()
            controller.setPageVisible(false)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateViewport(w, h)
        if (controller.snapshot.layout.bounds != null || inPip) {
            // A newly shown child may have been GONE during the current measure pass.
            postOnAnimation { if (!closed && isAttachedToWindow) requestLayout() }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            invalidate()
            if (colors.line) post(::finishButton)
        } else controller.setPageVisible(false)
    }

    override fun close() {
        if (closed) return
        closed = true
        linePipEntry = null
        placement.retain(null)
        removePageVisibilityListener()
        controller.setPageVisible(false)
        removeCallbacks(hideDownload)
        removeCallbacks(finishPipRequest)
        try {
            releaseControls()
        } finally {
            try {
                controller.returnTabsToFull()
            } finally {
                tabSwitcher?.unbindMiniTabs(windowBadge)
                tabSwitcher = null
                observer.close()
                bindings.values.forEach(MiniTabBinding::close)
                bindings.clear()
                favicons.close()
                download = null
            }
        }
    }

    private fun buildChrome() {
        addView(card)
        addView(dividerTrack)
        addView(divider)
        addView(floatCompanion)
        addView(closeTarget)
        addView(bubble)
        divider.addView(dividerGrip)
        card.addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        card.addView(addressSlot, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        column.addView(lineDockGrip, LinearLayout.LayoutParams(MATCH_PARENT, context.miniPx(26)))
        column.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, context.miniPx(if (colors.line) 54 else TARGET)))
        // The paint boundary is 44 dp; a 4 dp gutter gives both title buttons a 48 dp row.
        val titleRule = View(context).apply { setBackgroundColor(colors.border) }
        title.addView(titleRule, LayoutParams(MATCH_PARENT, context.miniPx(1)).apply {
            if (mountedV12) gravity = Gravity.BOTTOM else topMargin = context.miniPx(44)
        })
        if (colors.line) {
            titleRule.visibility = GONE
            title.setBackgroundColor(colors.chrome)
            titleRow.setPadding(0, context.miniPx(3), 0, context.miniPx(3))
            menu.contentDescription = context.getString(R.string.line_mini_menu)
            close.contentDescription = context.getString(R.string.line_mini_close)
            expand.contentDescription = context.getString(R.string.mini_full_screen)
        }
        title.addView(titleRow.apply {
            addView(if (colors.line) grip else favicon, LinearLayout.LayoutParams(
                context.miniPx(if (colors.line) 22 else 24), context.miniPx(if (colors.line) 22 else 24)))
            addView(if (mountedV12) address else titleText, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            if (mountedV12) addView(menu, buttonSize()) else addView(tabsButton, buttonSize())
            addView(expand, buttonSize())
            addView(close, buttonSize())
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        column.addView(toolbar, LinearLayout.LayoutParams(MATCH_PARENT, if (mountedV12) 0 else context.miniPx(TARGET)))
        toolbar.addView(back, buttonSize())
        toolbar.addView(reload, buttonSize())
        if (!mountedV12) toolbar.addView(address, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        toolbar.addView(askButton, buttonSize())
        if (!mountedV12) toolbar.addView(menu, buttonSize())
        column.addView(loadProgress, LinearLayout.LayoutParams(MATCH_PARENT, context.miniPx(2)))
        column.addView(findSlot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(pageArea, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        column.addView(dockCompanion, LinearLayout.LayoutParams(MATCH_PARENT, 0))
        pageFrame.addView(geckoView)
        pageArea.addView(pageFrame, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        pageArea.addView(resize, LayoutParams(context.miniPx(TARGET), context.miniPx(TARGET), Gravity.BOTTOM or Gravity.RIGHT))
        pageArea.addView(snackbar, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            marginStart = context.miniPx(8)
            bottomMargin = context.miniPx(8)
        })
        snackbar.addView(text(colors.surface, 14f).apply {
            setText(R.string.mini_downloaded)
            setPaddingRelative(context.miniPx(14), 0, context.miniPx(8), 0)
        })
        snackbar.addView(text(colors.surface, 14f).apply {
            setText(R.string.mini_open_download)
            minWidth = context.miniPx(TARGET)
            minHeight = context.miniPx(TARGET)
            gravity = Gravity.CENTER
            setPaddingRelative(context.miniPx(8), 0, context.miniPx(12), 0)
            isFocusable = true
            background = colors.ripple(context)
            setOnClickListener {
                if (isInteractive()) download?.let { (downloads, saved) -> downloads.open(saved) }
                hideDownload.run()
            }
        })
        bubble.setOnClickListener { perform(MiniAction.RESTORE) }
        bubble.setOnLongClickListener { showBubbleMenu(); true }
        card.miniAccessibilityActions(::windowActions)
        bubble.miniAccessibilityActions(::bubbleActions)
        resize.miniAccessibilityActions {
            if (isInteractive()) sizeActions() else emptyList()
        }
        divider.miniAccessibilityActions {
            if (isInteractive()) splitActions() else emptyList()
        }
    }

    private fun render(snapshot: MiniBrowserSnapshot) {
        syncBindings()
        if (snapshot !== controller.snapshot) return
        if (snapshot.focus != sourceFocus) {
            sourceFocus = snapshot.focus
            if (sourceFocus == MiniFocus.WORKSPACE && !snapshot.obscured && snapshot.foreground && isAttachedToWindow) {
                dismissAddress()
                card.clearFocus()
                host.focusWorkspace()
            }
        }
        val bounds = snapshot.layout.bounds
        val document = lineDocument()
        placement.retain(document)
        val showPip = inPip && !locked && !snapshot.obscured && selected != null && !closed &&
            (!colors.line || placement.showing(document))
        val showWindow = !closed && bounds != null && snapshot.state.isWindow && !inPip
        val showBubble = !closed && bounds != null && snapshot.state == MiniState.BUBBLE && !inPip
        val expanded = showWindow && !snapshot.layout.dockCollapsed
        if (snapshot.pageVisible && (!expanded || openingAddress || addressOverlay != null)) {
            controller.setPageVisible(false)
            return
        }
        if (!expanded) {
            if (!showBubble || !snapshot.dragging) releaseControls()
        } else if (snapshot.focus != MiniFocus.BROWSER) dismissAddress()
        if (snapshot !== controller.snapshot) return

        card.visibility = visibleWhen(showWindow || showPip)
        // #58: positionWindow() is the only place that shows the floating companion card, so keep it hidden whenever
        // the window is not shown (bubble, closed, picture in picture); otherwise it stays as a blank panel.
        if (!showWindow) floatCompanion.visibility = GONE
        val floating = showWindow && snapshot.state == MiniState.FLOAT
        lineDockGrip.visibility = visibleWhen(colors.line && expanded && snapshot.state == MiniState.DOCK_BOTTOM)
        if (showWindow || showPip) {
            card.background = if (colors.line) context.lineShape(LineFill.ground, if (floating) 26 else 0,
                if (floating) LineEdge.outline else null, 3)
                else context.miniBackground(colors.surface, if (floating) 12 else 0, colors.border.takeIf { floating })
            val inset = context.miniPx(if (colors.line && floating) 3 else 0)
            card.setPadding(inset, inset, inset, inset)
            card.clipToOutline = floating
            card.elevation = if (floating) context.miniPx(if (colors.line) 18 else 8).toFloat() else 0f
        }
        bubble.visibility = visibleWhen(showBubble)
        title.visibility = visibleWhen(showWindow)
        toolbar.visibility = visibleWhen(expanded && !mountedV12)
        pageArea.visibility = visibleWhen(expanded || showPip)
        pageFrame.pageLayoutWidth = if (expanded) snapshot.layout.pageLayoutWidth else null
        resize.visibility = visibleWhen(floating)
        if (showPip) place(card, 0, 0, width, height)
        else if (bounds != null && showWindow) positionWindow(bounds, snapshot)
        if (showBubble && bounds != null) place(bubble, bounds)
        positionDivider(bounds, snapshot, expanded && !floating && addressOverlay == null && !openingAddress)
        positionCloseTarget(snapshot.dragging && (showWindow || showBubble))
        snackbar.visibility = visibleWhen(expanded && download != null)
        animateNextPlacement = false
        if (lastLayout != snapshot.layout) {
            lastLayout = snapshot.layout
            host.onMiniLayoutChanged(snapshot.layout)
        }
        renderTab()
    }

    private fun syncBindings() {
        val tabs = controller.miniTabs
        val ids = tabs.map { it.id }.toSet()
        if (ids != badgeTabIds) {
            badgeTabIds = ids
            tabSwitcher?.refreshTabBadges(windowBadge)
        }
        val nextId = controller.selectedTab?.id
        if (nextId != selectedId) {
            val previous = selected
            selectedId = nextId
            previous?.cancelInteraction()
            releaseControls()
        }
        bindings.keys.filter { it !in ids }.forEach { id -> bindings.remove(id)?.close() }
        for (tab in tabs) {
            val binding = bindings.getOrPut(tab.id) {
                MiniTabBinding(
                    activity, tab, host.presentationFor(tab), host.playbackFor(tab), favicons,
                    hasMiniSurface = { geckoView.session === tab.session },
                    canInteract = { canInteractWithPage(tab.session) },
                    onDownloaded = { saved ->
                        bindings[tab.id]?.downloads?.let { downloads -> showDownloaded(downloads, saved) }
                    },
                    onChanged = { if (selectedId == tab.id) renderTab() },
                )
            }
            binding.syncSurface { host.presentationFor(tab) }
        }
    }

    private fun updatePageVisibility() {
        controller.setPageVisible(
            isInteractivePage() && !openingAddress && addressOverlay == null && hasWindowFocus() &&
                windowVisibility == VISIBLE && geckoView.isShown && !pageArea.isLayoutRequested &&
                generateSequence<View>(geckoView) { it.parent as? View }.all { it.alpha > 0f } &&
                pageArea.width > 0 && pageArea.height > 0 && geckoView.width > 0 && geckoView.height > 0 &&
                selected?.session?.let { it === geckoView.session } == true &&
                geckoView.getGlobalVisibleRect(visiblePageBounds) && !visiblePageBounds.isEmpty,
        )
    }

    private fun removePageVisibilityListener() {
        val observer = viewTreeObserver
        if (observer.isAlive) observer.removeOnPreDrawListener(checkPageVisibility)
    }

    private fun measureDockCompanion(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (dockCompanion.visibility != VISIBLE) return
        val height = MeasureSpec.getSize(heightMeasureSpec)
        findSlot.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
        val chromeHeight = title.layoutParams.height + toolbar.layoutParams.height +
            loadProgress.layoutParams.height + findSlot.measuredHeight
        val available = height - chromeHeight - context.miniPx(MIN_PAGE_HEIGHT)
        dockCompanion.layoutParams.height = available.coerceIn(0, context.miniPx(COMPANION_HEIGHT))
    }

    private fun renderTab() {
        if (colors.line) {
            val document = lineDocument()
            placement.retain(document)
            if (inPip && !placement.showing(document)) card.visibility = GONE
        }
        val binding = selected
        val state = controller.snapshot
        val page = binding?.page
        val domain = MiniTabBinding.hostOf(page?.address.orEmpty())
        titleText.text = if (state.layout.dockCollapsed) page?.title.orEmpty().ifBlank { domain } else domain
        if (titleText.text.isEmpty()) titleText.setText(R.string.mini_browser)
        favicon.render(page?.favicon, domain)
        tabsButton.text = state.tabCount.toString()
        tabsButton.contentDescription = tabCountLabel()
        val showAddress = page?.address.orEmpty().ifBlank { context.getString(R.string.address_hint) }
        address.text = if (mountedV12) titleText.text else showAddress
        address.contentDescription = context.getString(R.string.mini_address_value, showAddress)
        address.isEnabled = binding != null && (!mountedV12 || !state.layout.dockCollapsed)
        layoutTitle(state.layout.bounds?.width ?: 0f)
        layoutToolbar(state.layout.bounds?.width ?: 0f)
        back.isEnabled = binding != null && page?.canGoBack != false
        back.alpha = if (back.isEnabled) 1f else 0.45f
        reload.isEnabled = binding != null
        loadProgress.visibility = visibleWhen((toolbar.visibility == VISIBLE || mountedV12 && state.state.isWindow && !state.layout.dockCollapsed) && page?.loading == true)
        loadProgress.progress = page?.progress?.coerceIn(0, 100) ?: 0
        bubble.render(page, domain, state.watchAttached)
        renderFailure(binding?.failure)
        if (lastPageId != selectedId || lastPage != page) {
            lastPageId = selectedId
            lastPage = page
            host.onMiniPageChanged(selectedId, page)
        }
    }

    /** Bug #78: show the same error page as the full browser over the mini page while a load has failed. */
    private fun renderFailure(failure: BrowserFailure?) {
        if (errorPage?.first == failure) return
        errorPage?.second?.let(pageArea::removeView)
        errorPage = failure?.let { shown ->
            val page = if (colors.line) miniLineErrorPage(activity, shown,
                retry = { if (isInteractive() && selected?.failure == shown) selected?.retry() },
                openFull = { if (selected?.failure == shown) perform(MiniAction.FULL_SCREEN) },
                back = {
                    val tab = selected
                    if (isInteractive() && tab != null && tab.failure == shown) {
                        if (tab.page.canGoBack == true) tab.session.goBack(true) else perform(MiniAction.CLOSE)
                    }
                })
            else browserErrorPage(activity, shown) { selected?.retry() }
            shown to page.also {
                pageArea.addView(page, 1, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
        }
    }

    private fun layoutTitle(windowWidth: Float) {
        if (colors.line) {
            val floating = controller.snapshot.state == MiniState.FLOAT
            grip.visibility = visibleWhen(floating)
            titleRow.setPadding(context.miniPx(if (floating) 16 else 20), context.miniPx(3), 0, context.miniPx(3))
            (address.layoutParams as LinearLayout.LayoutParams).let { params ->
                if (params.marginStart != 0) { params.marginStart = 0; address.layoutParams = params }
            }
            close.visibility = VISIBLE
            menu.visibility = VISIBLE
            menu.setImageResource(when {
                floating -> Signs.drawable.line_icon_more
                controller.paired -> Signs.drawable.line_icon_mini
                else -> Signs.drawable.line_icon_split
            })
            menu.imageTintList = android.content.res.ColorStateList.valueOf(colors.chromeInk)
            menu.contentDescription = context.getString(if (floating) R.string.line_mini_menu else R.string.line_mini_float)
            menu.setOnClickListener {
                if (isInteractive()) { if (floating) showMenu() else perform(MiniAction.DOCK) }
            }
            menu.setOnLongClickListener { if (isInteractive()) showMenu(); true }
            expand.setOnClickListener { if (isInteractive()) perform(MiniAction.FULL_SCREEN) }
            return
        }
        val width = context.miniPx(windowWidth)
        val target = context.miniPx(TARGET)
        val leading = context.miniPx(12)
        val icon = context.miniPx(24)
        val gap = context.miniPx(8)
        val titleMinimum = context.miniPx(24)
        val collapsed = mountedV12 && controller.snapshot.layout.dockCollapsed
        val titleWithIcon = (if (collapsed) 1 else if (mountedV12) 3 else 2) * target + leading + icon + gap + titleMinimum
        val showFavicon = width >= titleWithIcon
        val padding = if (showFavicon) leading else 0
        if (titleRow.paddingStart != padding) titleRow.setPaddingRelative(padding, 0, 0, 0)
        favicon.visibility = visibleWhen(showFavicon)
        tabsButton.visibility = visibleWhen(!mountedV12 && width >= titleWithIcon + target)
        if (mountedV12) {
            close.visibility = visibleWhen(!collapsed)
            menu.visibility = visibleWhen(!collapsed)
        }
        val label = if (mountedV12) address else titleText
        val labelParams = label.layoutParams as LinearLayout.LayoutParams
        val margin = if (showFavicon) gap else 0
        if (labelParams.marginStart != margin) {
            labelParams.marginStart = margin
            label.layoutParams = labelParams
        }
    }

    private fun layoutToolbar(windowWidth: Float) {
        if (mountedV12) {
            listOf(back, reload, askButton).forEach { it.visibility = GONE }
            return
        }
        val extraTargets = context.miniPx(windowWidth) / context.miniPx(TARGET) - 2
        val hasAsk = companion != null || host.askTutor != null
        back.visibility = visibleWhen(extraTargets >= 1)
        askButton.visibility = visibleWhen(hasAsk && extraTargets >= 2)
        reload.visibility = visibleWhen(extraTargets >= if (hasAsk) 3 else 2)
    }

    private fun updateViewport(w: Int = width, h: Int = height) {
        val wide = wideOverride ?: (
            w / density >= WIDE_DP || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            )
        controller.setViewport(w / density, h / density, wide)
        if (inPip) render(controller.snapshot)
    }

    private fun positionWindow(bounds: MiniBounds, snapshot: MiniBrowserSnapshot) {
        val companionContent = companionView
        val floating = snapshot.state == MiniState.FLOAT
        val extra = if (floating && companionContent != null) {
            minOf(context.miniPx(COMPANION_HEIGHT + COMPANION_GAP), (height - context.miniPx(bounds.height)).coerceAtLeast(0))
        } else 0
        val x = context.miniPx(bounds.left)
        val y = minOf(context.miniPx(bounds.top), (height - context.miniPx(bounds.height) - extra).coerceAtLeast(0))
        val w = context.miniPx(bounds.width)
        val h = context.miniPx(bounds.height)
        place(card, x, y, w, h)
        val companionSlot = if (floating) floatCompanion else dockCompanion
        floatCompanion.visibility = visibleWhen(floating && extra > context.miniPx(COMPANION_GAP))
        dockCompanion.visibility = visibleWhen(!floating && companionContent != null)
        if (companionContent != null && companionContent.parent !== companionSlot) {
            (companionContent.parent as? FrameLayout)?.removeView(companionContent)
            companionSlot.addView(companionContent, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        if (floatCompanion.visibility == VISIBLE) {
            place(floatCompanion, x, y + h + context.miniPx(COMPANION_GAP), w, extra - context.miniPx(COMPANION_GAP))
        }
    }

    private fun positionDivider(bounds: MiniBounds?, snapshot: MiniBrowserSnapshot, show: Boolean) {
        divider.visibility = visibleWhen(show && bounds != null && snapshot.state.isDocked)
        dividerTrack.visibility = divider.visibility
        if (colors.line) {
            dividerTrack.visibility = GONE
            dividerGrip.visibility = visibleWhen(snapshot.state == MiniState.DOCK_SIDE)
            dividerGrip.background = context.lineShape(LineFill.handleDark, 3)
        }
        if (divider.visibility == GONE || bounds == null) return
        if (controller.paired) {
            val grip = context.miniPx(PAIR_GRIP)
            val boundary = context.miniPx(bounds.left) - grip
            dividerTrack.visibility = VISIBLE
            dividerTrack.setBackgroundColor(LineFill.raised.of(activity))
            place(dividerTrack, boundary, context.miniPx(bounds.top), grip, context.miniPx(bounds.height))
            val touch = context.miniPx(TARGET)
            place(divider, boundary - (touch - grip) / 2, context.miniPx(bounds.top), touch, context.miniPx(bounds.height))
            if (dividerGrip.layoutParams.height != context.miniPx(52)) {
                dividerGrip.layoutParams = LayoutParams(context.miniPx(6), context.miniPx(52), Gravity.CENTER)
            }
            return
        }
        val side = snapshot.state == MiniState.DOCK_SIDE
        val size = context.miniPx(TARGET)
        val splitX = if (side) context.miniPx(bounds.left) else width / 2
        val splitY = if (side) height / 2 else context.miniPx(bounds.top) + if (colors.line) context.miniPx(13) else 0
        if (side) place(dividerTrack, splitX, 0, context.miniPx(1), height)
        else place(dividerTrack, 0, splitY, width, context.miniPx(1))
        place(divider, (splitX - size / 2).coerceAtLeast(0), (splitY - size / 2).coerceAtLeast(0), size, size)
        val gripW = context.miniPx(if (side) if (mountedV12) 6 else 4 else if (mountedV12) 44 else 24)
        val gripH = context.miniPx(if (side) if (mountedV12) 48 else 24 else if (mountedV12) 5 else 4)
        if (dividerGrip.layoutParams.width != gripW || dividerGrip.layoutParams.height != gripH) {
            dividerGrip.layoutParams = LayoutParams(gripW, gripH, Gravity.CENTER)
        }
        snapshot.layout.dockFraction?.let {
            val percent = context.getString(R.string.mini_split_state, (it * 100).roundToInt())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) divider.stateDescription = percent
        }
    }

    private fun positionCloseTarget(show: Boolean) {
        closeTarget.visibility = visibleWhen(show)
        if (!show) return
        val targetHeight = context.miniPx(80)
        val targetWidth = minOf(width, context.miniPx(160))
        place(closeTarget, (width - targetWidth) / 2, (height - targetHeight - context.miniPx(8)).coerceAtLeast(0),
            targetWidth, targetHeight)
    }

    private fun place(view: View, bounds: MiniBounds) = place(
        view, context.miniPx(bounds.left), context.miniPx(bounds.top), context.miniPx(bounds.width), context.miniPx(bounds.height),
    )

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int) {
        val previous = view.layoutParams as? LayoutParams
        if (previous?.width == w && previous.height == h && previous.leftMargin == x && previous.topMargin == y) return
        val animate = animateNextPlacement && !prefersReducedMotion() && view.isLaidOut &&
            (view === card || view === bubble) && previous != null && previous.width == w && previous.height == h
        view.animate().cancel()
        view.translationX = if (animate) view.x - x else 0f
        view.translationY = if (animate) view.y - y else 0f
        view.layoutParams = LayoutParams(w, h, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = x
            topMargin = y
        }
        if (animate) view.animate().translationX(0f).translationY(0f).setDuration(160).start()
    }

    private fun releaseControls() {
        menus.dismiss()
        dismissAddress()
        dismissFind()
        dismissCompanion()
        selected?.cancelInteraction()
        gestures.reset()
        cancelPendingInputEvents()
        if (card.hasFocus()) card.clearFocus()
    }

    private fun perform(action: MiniAction) {
        if (!isInteractive()) return
        animateNextPlacement = action in moveActions
        try {
            val companion = controller.selectedTab?.takeIf { action == MiniAction.CLOSE && controller.paired }
            if (companion != null && alongsideOwner?.closeSidePage(this, companion.id) == true) return
            controller.perform(action)?.let(host::openInFull)
            updatePair()
        } finally {
            animateNextPlacement = false
        }
    }

    private fun openAddress() {
        val binding = selected ?: return
        val id = selectedId ?: return
        if (!isInteractivePage() || addressOverlay != null || openingAddress) return
        dismissFind()
        openingAddress = true
        controller.setOmniboxFocused(true)
        addressSlot.visibility = VISIBLE
        try {
            val request = MiniOmniboxRequest(
                tabId = id,
                address = binding.page.address,
                navigate = { target ->
                    val checked = webAddress(target)?.toASCIIString()
                    if (checked == null || !isInteractivePage() || selectedId != id) false
                    else {
                        dismissAddress()
                        binding.session.loadUri(checked)
                        true
                    }
                },
                selectTab = { tab ->
                    dismissAddress()
                    isInteractivePage() && controller.selectTab(tab)
                },
                dismiss = ::dismissAddress,
                ask = if (companion != null || host.askTutor != null) {
                    { dismissAddress(); showAsk() }
                } else null,
            )
            val overlay = omnibox?.open(activity, addressSlot, request) ?: openSharedOmnibox(request)
            if (openingAddress) addressOverlay = overlay else overlay.close()
        } catch (failure: RuntimeException) {
            dismissAddress()
            throw failure
        } finally {
            openingAddress = false
        }
    }

    private fun openSharedOmnibox(request: MiniOmniboxRequest): AutoCloseable {
        val overlay = OmniboxOverlay(
            activity, privateMode = false, preferences = chromePreferences, history = HistoryStore.personal(activity),
            tabs = {
                controller.miniTabs.map { tab ->
                    val page = bindings[tab.id]?.page
                    OmniboxTab(tab.id, page?.address?.takeIf(String::isNotBlank), page?.title.orEmpty())
                }
            },
            navigate = { request.navigate(it) },
            selectTab = { request.selectTab(it) },
            share = ::share,
            onDismiss = request.dismiss,
        )
        host.askFromOmnibox?.let { overlay.setHostHooks(OmniboxHostHooks(onAsk = it)) }
        addressSlot.addView(overlay.view, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // In a small dock the editor stays above the IME while suggestions scroll inside the card.
        overlay.show(request.address, AddressBarPosition.TOP, restoreFocus = address)
        return overlay
    }

    private fun dismissAddress() {
        if (addressOverlay == null && !openingAddress) return
        openingAddress = false
        val current = addressOverlay
        addressOverlay = null
        current?.close()
        addressSlot.removeAllViews()
        addressSlot.visibility = GONE
        controller.setOmniboxFocused(false)
    }

    private fun showAsk() {
        if (!isInteractivePage()) return
        val tutor = host.askTutor
        when {
            tutor != null && companion != null -> showItems(if (askButton.visibility == VISIBLE) askButton else menu, listOf(
                item(R.string.mini_ask_tutor) { controller.setFocus(MiniFocus.WORKSPACE); tutor() },
                item(R.string.mini_ask_claude, run = ::toggleCompanion),
            ))
            tutor != null -> {
                controller.setFocus(MiniFocus.WORKSPACE)
                tutor()
            }
            else -> toggleCompanion()
        }
    }

    private fun toggleCompanion() {
        val adapter = companion ?: return
        val tab = controller.selectedTab ?: return
        val page = selected?.page ?: return
        if (!isInteractivePage()) return
        if (companionView != null) {
            dismissCompanion()
        } else {
            companionView = adapter.create(activity, MiniCompanionRequest(tab, page, geckoView) {
                dismissCompanion()
                render(controller.snapshot)
            })
        }
        render(controller.snapshot)
    }

    private fun dismissCompanion() {
        val panel = companionView ?: return
        companionView = null
        (panel.parent as? FrameLayout)?.removeView(panel)
        (panel as? AutoCloseable)?.close()
        dockCompanion.visibility = GONE
        floatCompanion.visibility = GONE
    }

    private fun openFind() {
        val binding = selected ?: return
        if (!isInteractivePage()) return
        dismissAddress()
        dismissFind()
        val findPanel = MiniFindPanel(activity, colors, binding.session, ::dismissFind)
        find = findPanel
        findSlot.addView(findPanel, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        findPanel.focusQuery()
    }

    private fun dismissFind() {
        val panel = find ?: return
        find = null
        panel.close()
        findSlot.removeView(panel)
    }

    private fun share() {
        val url = selected?.page?.address?.takeIf(String::isNotBlank) ?: return
        share(url)
    }

    private fun share(url: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        try {
            activity.startActivity(Intent.createChooser(send, context.getString(R.string.share_page)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.share_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setDesktopSite(session: GeckoSession, enabled: Boolean) {
        session.settings.userAgentMode = if (enabled) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        session.settings.viewportMode = if (enabled) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        session.reload()
    }

    private fun showDownloaded(downloads: MiniDownloads, saved: DownloadRecord) {
        if (closed) return
        download = downloads to saved
        snackbar.visibility = visibleWhen(isInteractivePage())
        removeCallbacks(hideDownload)
        val accessibility = context.getSystemService(AccessibilityManager::class.java)
        val duration = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            accessibility?.getRecommendedTimeoutMillis(
                6000, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
            ) ?: 6000
        } else 6000
        postDelayed(hideDownload, duration.toLong())
    }

    /** A Line sheet holds focus. The host accepts a put-aside only from the focused workspace.
     *  CLOSE keeps the selected Personal session alive and notifies its existing bar observer. */
    private fun finishButton() {
        if (placement.takeButton(lineDocument(), hasWindowFocus()) && isInteractivePage()) {
            perform(MiniAction.CLOSE)
        }
    }

    private fun showMenu() {
        val tab = selected ?: return
        val document = lineDocument()
        val v12 = chromePreferences.v12Look
        val desktop = tab.session.settings.userAgentMode == GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        val actions = buildList {
            if (!v12 && back.visibility == GONE && back.isEnabled) {
                add(item(R.string.mini_back) { tab.session.goBack(true) })
            }
            if (!v12 && reload.visibility == GONE) add(item(R.string.reload_page) { tab.session.reload() })
            if (!v12 && askButton.visibility == GONE && (companion != null || host.askTutor != null)) {
                add(item(R.string.mini_ask, run = ::showAsk))
            }
            if (!v12 && tabsButton.visibility == GONE) add(MiniMenuItem(tabCountLabel(), icon = V12Icon.TABS) { showTabs(menu) })
            add(item(R.string.mini_full_browser) { perform(MiniAction.FULL_SCREEN) })
            val docked = controller.snapshot.state.isDocked
            val dockLabel = if (docked) R.string.mini_float else if (!v12) R.string.mini_dock
                else if (isWide()) R.string.mini_dock_to_side else R.string.mini_dock_to_bottom
            add(item(dockLabel) { perform(MiniAction.DOCK) }.apply {
                if (v12) accessibilityLabel = context.getString(if (docked) R.string.mini_float else R.string.mini_dock)
            })
            if (!colors.line) {
                add(item(if (v12) R.string.mini_minimise_to_bubble else R.string.mini_minimise) {
                    perform(MiniAction.MINIMISE)
                }.apply { if (v12) accessibilityLabel = context.getString(R.string.mini_minimise) })
            } else if (document != null) {
                add(item(R.string.mini_minimise_to_bubble) {
                    placement.requestButton(document, lineDocument())
                    post(::finishButton)
                })
            }
            add(item(R.string.mini_size) { showSizes(menu) }.apply {
                if (v12) segments = inlineSizes()
            })
            if (v12) {
                addAll(moveMenuItems().take(1))
                add(item(R.string.mini_separate_window) {}.apply { enabled = false })
            } else {
                addAll(moveMenuItems())
                add(item(R.string.mini_make_bigger) { perform(MiniAction.MAKE_BIGGER) })
                add(item(R.string.mini_make_smaller) { perform(MiniAction.MAKE_SMALLER) })
            }
            add(item(R.string.desktop_site, desktop) { setDesktopSite(tab.session, !desktop) })
            add(item(R.string.find_in_page, run = ::openFind))
            if (tab.page.address.isNotBlank()) add(item(R.string.share_page, run = ::share))
            if (v12) {
                // Keep the existing movement and incremental resize actions below the frame's primary rows.
                addAll(moveMenuItems().drop(1))
                add(item(R.string.mini_make_bigger) { perform(MiniAction.MAKE_BIGGER) })
                add(item(R.string.mini_make_smaller) { perform(MiniAction.MAKE_SMALLER) })
                if (back.isEnabled) add(item(R.string.mini_back) { tab.session.goBack(true) })
                add(item(R.string.reload_page) { tab.retry() })
                if (companion != null || host.askTutor != null) add(item(R.string.mini_ask, run = ::showAsk))
                add(MiniMenuItem(if (colors.line) context.getString(R.string.line_mini_another) else tabCountLabel(), icon = V12Icon.TABS) {
                    showTabs(menu)
                }.apply { key = R.string.line_mini_another })
            }
            if (document != null && fullscreen.supportsPictureInPicture) {
                add(item(R.string.line_mini_keep, placement.enabled(document)) {
                    placement.toggle(document, lineDocument())
                })
            }
            if (host.openFullDrive != null) {
                val taskId = controller.selectedTab?.let(host::driveTaskFor)?.takeIf(String::isNotBlank)
                if (taskId != null) add(item(R.string.mini_let_claude_drive) { letClaudeDrive(taskId) })
            }
            add(item(R.string.mini_close) { perform(MiniAction.CLOSE) })
        }
        // Ask before the menu takes focus, while the selected page still has its selection.
        val rows = controller.selectedTab?.let(host::miniMenuRows).orEmpty()
        showItems(menu, actions, MiniMainMenu(v12, miniHostItems(rows), host::onMiniMenuShown).apply {
            title = address.text.toString()
            otherPages = (controller.snapshot.tabCount - 1).coerceAtLeast(0)
        })
    }

    private fun inlineSizes(): List<MiniMenuItem> {
        val fraction = controller.snapshot.layout.dockFraction
        val selected = controller.selectedQuickSize()
        val labels = listOf(R.string.mini_size_small, R.string.mini_size_medium, R.string.mini_size_large)
        val splitLabels = listOf(R.string.mini_split_small, R.string.mini_split_medium, R.string.mini_split_large)
        return quickSizes.mapIndexed { index, action ->
            item(labels[index], selected == action) { perform(action) }.apply {
                if (fraction != null) accessibilityLabel = context.getString(splitLabels[index])
            }
        }
    }

    private fun showResizeSizes(): Unit = showSizes(resize)

    private fun showSizes(anchor: View, split: Boolean = controller.snapshot.state.isDocked) {
        val labels = if (split) {
            listOf(R.string.mini_split_small, R.string.mini_split_medium, R.string.mini_split_large)
        } else listOf(R.string.mini_size_small, R.string.mini_size_medium, R.string.mini_size_large)
        showItems(anchor, quickSizes.zip(labels) { action, label -> item(label) { perform(action) } })
    }

    private fun showBubbleMenu() {
        val tab = selected ?: return
        showItems(bubble, buildList {
            add(item(R.string.mini_restore) { perform(MiniAction.RESTORE) })
            if (tab.canControlPlayback) {
                val play = !tab.playbackState.playing
                val label = if (play) R.string.browser_play else R.string.browser_pause
                add(item(label) { tab.setPlaying(play) })
            }
            addAll(moveMenuItems())
            add(item(R.string.mini_close) { perform(MiniAction.CLOSE) })
        })
    }

    private fun showTabs(anchor: View): Unit = showItems(anchor, controller.miniTabs.mapIndexed { index, tab ->
        val page = bindings[tab.id]?.page
        val label = page?.title.orEmpty().ifBlank { MiniTabBinding.hostOf(page?.address.orEmpty()) }
            .ifBlank { context.getString(R.string.personal_tab_number, index + 1) }
        MiniMenuItem(label, tab.id == selectedId) { controller.selectTab(tab.id) }
    })

    private fun tabCountLabel(): String {
        val count = controller.snapshot.tabCount
        return resources.getQuantityString(R.plurals.tab_count, count, count)
    }

    private fun showItems(anchor: View, items: List<MiniMenuItem>, mainMenu: MiniMainMenu? = null) {
        controller.onOwnerInput()
        val menuWidth = minOf(width, maxOf(context.miniPx(208), minOf(card.width, context.miniPx(280))))
        if (menuWidth > 0) menus.show(anchor, menuWidth, items, prefersReducedMotion(), ::isInteractive, mainMenu)
    }

    private fun windowActions(): List<MiniAccessibilityAction> {
        if (!isInteractive() || !controller.snapshot.state.isWindow) return emptyList()
        return moveAccessibilityActions() + sizeActions() + listOf(
            action(R.id.mini_dock, if (controller.snapshot.state.isDocked) R.string.mini_float else R.string.mini_dock, MiniAction.DOCK),
            action(R.id.mini_minimise, R.string.mini_minimise, MiniAction.MINIMISE),
            action(R.id.mini_full_screen, R.string.mini_full_screen, MiniAction.FULL_SCREEN),
            action(R.id.mini_close, R.string.mini_close, MiniAction.CLOSE),
        )
    }

    private fun bubbleActions(): List<MiniAccessibilityAction> {
        if (!isInteractive() || controller.snapshot.state != MiniState.BUBBLE) return emptyList()
        return moveAccessibilityActions() + listOf(
            action(R.id.mini_restore, R.string.mini_restore, MiniAction.RESTORE),
            action(R.id.mini_close, R.string.mini_close, MiniAction.CLOSE),
        )
    }

    private fun moveMenuItems(): List<MiniMenuItem> = moveAccessibilityActions().map { item(it.label, run = it.run) }

    private fun moveAccessibilityActions(): List<MiniAccessibilityAction> {
        if (controller.snapshot.state.isDocked) return emptyList()
        val vertical = listOf(
            action(R.id.mini_move_top, R.string.mini_move_top, MiniAction.MOVE_TOP),
            action(R.id.mini_move_bottom, R.string.mini_move_bottom, MiniAction.MOVE_BOTTOM),
        )
        if (controller.snapshot.state != MiniState.BUBBLE && !isWide()) return vertical
        return vertical + listOf(
            action(R.id.mini_move_left, R.string.mini_move_left, MiniAction.MOVE_LEFT),
            action(R.id.mini_move_right, R.string.mini_move_right, MiniAction.MOVE_RIGHT),
        )
    }

    private fun sizeActions() = listOf(
        action(R.id.mini_make_bigger, R.string.mini_make_bigger, MiniAction.MAKE_BIGGER),
        action(R.id.mini_make_smaller, R.string.mini_make_smaller, MiniAction.MAKE_SMALLER),
    )

    private fun splitActions() = listOf(
        action(R.id.mini_split_small, R.string.mini_split_small, MiniAction.SIZE_SMALL),
        action(R.id.mini_split_medium, R.string.mini_split_medium, MiniAction.SIZE_MEDIUM),
        action(R.id.mini_split_large, R.string.mini_split_large, MiniAction.SIZE_LARGE),
    )

    private fun action(id: Int, label: Int, action: MiniAction) = MiniAccessibilityAction(id, label) { perform(action) }

    private fun gestureAt(x: Float, y: Float): MiniGesture? {
        val state = controller.snapshot.state
        return when {
            divider.contains(x, y) -> MiniGesture.DIVIDER
            bubble.contains(x, y) -> MiniGesture.MOVE
            state == MiniState.FLOAT && isInteractivePage() && addressOverlay == null && card.contains(x, y) -> when {
                y - card.y < title.height -> MiniGesture.MOVE
                resize.contains(x - card.x - pageArea.x, y - card.y - pageArea.y) -> MiniGesture.RESIZE
                else -> null
            }
            else -> null
        }
    }

    private fun beginGesture(gesture: MiniGesture) {
        menus.dismiss()
        if (gesture == MiniGesture.MOVE) controller.beginDrag()
    }

    private fun moveGesture(gesture: MiniGesture, event: MotionEvent, dx: Float, dy: Float) {
        when (gesture) {
            MiniGesture.MOVE -> {
                controller.dragBy(dx / density, dy / density)
                closeTarget.alpha = if (hitCloseTarget(event)) 1f else 0.84f
            }
            MiniGesture.RESIZE -> controller.resizeBy(dx / density, dy / density)
            MiniGesture.DIVIDER -> controller.previewDock(fractionAt(event))
        }
    }

    private fun finishGesture(gesture: MiniGesture, event: MotionEvent, vx: Float, vy: Float) {
        when (gesture) {
            MiniGesture.MOVE -> {
                animateNextPlacement = true
                try {
                    controller.endDrag(vx / density, vy / density, hitCloseTarget(event))
                } finally {
                    animateNextPlacement = false
                }
            }
            MiniGesture.DIVIDER -> controller.snapDock(fractionAt(event))
            MiniGesture.RESIZE -> Unit
        }
    }

    private fun cancelGesture(gesture: MiniGesture) {
        when (gesture) {
            MiniGesture.MOVE -> controller.cancelDrag()
            MiniGesture.DIVIDER -> controller.cancelDockPreview()
            MiniGesture.RESIZE -> Unit
        }
    }

    private fun fractionAt(event: MotionEvent): Float = if (controller.snapshot.state == MiniState.DOCK_SIDE) {
        if (controller.paired) controller.pairShare(event.x / density) else 1f - event.x / width.coerceAtLeast(1)
    } else 1f - event.y / height.coerceAtLeast(1)

    private fun hitCloseTarget(event: MotionEvent): Boolean {
        if (closeTarget.visibility != VISIBLE) return false
        val half = context.miniPx(28)
        val centerX = closeTarget.x + closeTarget.width / 2
        val centerY = closeTarget.y + half
        return kotlin.math.hypot(event.x - centerX, event.y - centerY) <= half
    }

    private fun View.contains(x: Float, y: Float): Boolean =
        visibility == VISIBLE && x >= this.x && x < this.x + width && y >= this.y && y < this.y + height

    private fun isWide(): Boolean = wideOverride ?: (
        width / density >= WIDE_DP || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        )
    private fun isInteractive(): Boolean = !closed && !inPip && controller.snapshot.visible
    private fun isInteractivePage(): Boolean = isInteractive() && controller.snapshot.state.isWindow &&
        !controller.snapshot.layout.dockCollapsed
    private fun canInteractWithPage(session: GeckoSession?): Boolean = session != null &&
        isInteractivePage() && controller.snapshot.foreground && !controller.snapshot.obscured &&
        !openingAddress && addressOverlay == null && windowVisibility == VISIBLE &&
        geckoView.isShown && geckoView.session === session
    private fun prefersReducedMotion() = reducedMotion || !ValueAnimator.areAnimatorsEnabled()
    private fun visibleWhen(visible: Boolean) = if (visible) VISIBLE else GONE
    private fun buttonSize() = LinearLayout.LayoutParams(context.miniPx(TARGET), context.miniPx(TARGET))
    private fun item(label: Int, checked: Boolean? = null, run: () -> Unit) = MiniMenuItem(
        context.getString(label), checked, when (label) {
            R.string.mini_full_browser, R.string.mini_separate_window -> V12Icon.EXTERNAL
            R.string.mini_float, R.string.mini_dock, R.string.mini_minimise, R.string.mini_restore -> V12Icon.MINI
            R.string.mini_size -> V12Icon.ZOOM
            R.string.mini_make_bigger -> V12Icon.PLUS
            R.string.mini_make_smaller -> V12Icon.MINUS
            R.string.desktop_site -> V12Icon.DESKTOP
            R.string.find_in_page -> V12Icon.SEARCH
            R.string.share_page -> V12Icon.SHARE
            R.string.mini_close -> V12Icon.CLOSE
            R.string.mini_back -> V12Icon.BACK
            R.string.reload_page -> V12Icon.RELOAD
            R.string.mini_ask, R.string.mini_ask_tutor, R.string.mini_ask_claude, R.string.mini_let_claude_drive -> V12Icon.ASK
            else -> null
        }, run,
    ).apply {
        key = label
        symbol = when (label) {
            R.string.mini_full_browser -> MiniSymbol.EXPAND
            R.string.mini_float -> MiniSymbol.FLOAT
            R.string.mini_dock, R.string.mini_dock_to_bottom, R.string.mini_dock_to_side -> MiniSymbol.DOCK
            R.string.mini_minimise, R.string.mini_minimise_to_bubble -> MiniSymbol.MINIMISE
            R.string.mini_move_top -> MiniSymbol.MOVE_UP
            R.string.mini_move_bottom -> MiniSymbol.MOVE_DOWN
            R.string.mini_move_left -> MiniSymbol.MOVE_LEFT
            R.string.mini_move_right -> MiniSymbol.MOVE_RIGHT
            else -> null
        }
    }

    private fun button(symbol: MiniSymbol, label: Int, color: Int = colors.chromeInk, run: () -> Unit) =
        miniButton(context, colors, symbol, label, color) { if (isInteractive()) run() }

    private fun text(color: Int, size: Float) = TextView(context).apply {
        setTextColor(color)
        textSize = size
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private companion object {
        const val TARGET = 48
        const val WIDE_DP = 700
        const val MIN_PAGE_HEIGHT = 48
        const val COMPANION_HEIGHT = 128
        const val COMPANION_GAP = 4
        const val PIP_CALLBACK_TIMEOUT_MS = 800L
        val quickSizes = listOf(MiniAction.SIZE_SMALL, MiniAction.SIZE_MEDIUM, MiniAction.SIZE_LARGE)
        val moveActions = setOf(MiniAction.MOVE_TOP, MiniAction.MOVE_BOTTOM, MiniAction.MOVE_LEFT, MiniAction.MOVE_RIGHT)
    }
}
