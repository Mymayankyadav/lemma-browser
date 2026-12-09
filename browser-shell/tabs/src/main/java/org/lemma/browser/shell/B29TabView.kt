// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ManualTabIcons
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ask.AskChatTransport
import org.lemma.browser.shell.ask.AskControls
import org.lemma.browser.shell.ask.AttachedAskPanel
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.lemma.browser.shell.chrome.BrowserError
import org.lemma.browser.shell.chrome.BrowserFailure
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.chrome.BrowserToolbar
import org.lemma.browser.shell.chrome.ChromeScroll
import org.lemma.browser.shell.chrome.GeckoChromeSession
import org.lemma.browser.shell.chrome.NavigationState
import org.lemma.browser.shell.chrome.ToolbarState
import org.lemma.browser.shell.chrome.browserDisplayAddress
import org.lemma.browser.shell.chrome.browserErrorPage
import org.lemma.browser.shell.chrome.dp
import org.lemma.browser.shell.chrome.navigationDenial
import org.lemma.browser.shell.features.BrowserDownloadRetry
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserFullscreen
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.features.MediaPlaybackService
import org.lemma.browser.shell.features.downloadOrigin
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.history.HistoryControls
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.HistoryVisits
import org.lemma.browser.shell.library.BrowserLibrary
import org.lemma.browser.shell.library.ClearBrowsingData
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataResult
import org.lemma.browser.shell.library.ClearDataType
import org.lemma.browser.shell.library.GeckoBrowsingDataStorage
import org.lemma.browser.shell.library.LibraryPage
import org.lemma.browser.shell.library.LibraryTabActivity
import org.lemma.browser.shell.library.LibraryTabTimes
import org.lemma.browser.shell.memory.KeptMemorySink
import org.lemma.browser.shell.memory.MemoryInboxControls
import org.lemma.browser.shell.newtab.NewTabDestination
import org.lemma.browser.shell.newtab.NewTabHooks
import org.lemma.browser.shell.newtab.NewTabPage
import org.lemma.browser.shell.newtab.NewTabPrivateLock
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.OmniboxHostHooks
import org.lemma.browser.shell.omnibox.OmniboxOverlay
import org.lemma.browser.shell.omnibox.OmniboxTab
import org.lemma.browser.shell.omnibox.SuggestionProvider
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.io.InputStream
import java.lang.ref.WeakReference
import android.widget.FrameLayout.LayoutParams as FrameParams

/** A badge for a Personal tab the host has opened in a mini browser window. */
data class TabBadge(val contentDescription: String, val icon: Drawable? = null)

fun interface TabBadgeProvider {
    fun badgeFor(tabId: String): TabBadge?
}

/** The foreground shell owns the switcher, live browser sessions, and their transient windows. */
class ManualTabView private constructor(
    private val activity: Activity,
    private var startPage: String,
    private val privateMode: Boolean,
    private val store: PersonalTabStore?,
    private val openPrivate: (() -> Unit)?,
    extraControls: List<View>,
    private val canRenderPrivateThumbnails: () -> Boolean = { false },
    private val leavePrivate: () -> Unit = {},
    initiallyLocked: Boolean = false,
    showSwitcherInitially: Boolean = false,
    private val onSystemOwnerInvalidated: (ManualPageFeatures) -> Unit = {},
    private val onSystemOwnerReady: () -> Unit = {},
) : LinearLayout(activity), AutoCloseable {
    private val profiles = ProfileManager(activity)
    private val downloadOwner = WeakReference(this)
    // Private activities never construct a personal history, memory, or pinned-answer store.
    private val history = if (privateMode) null else HistoryStore.personal(activity)
    private val historyControls = history?.let { HistoryControls(activity, it, ::navigate) }
    private val libraryTabTimes = history?.let { LibraryTabTimes(activity) }
    private val downloads by lazy { history?.let { DownloadController.forContext(activity) } }
    private val browsingData by lazy {
        history?.let { store ->
            val controller = checkNotNull(downloads)
            ClearBrowsingData(store, { since, until, finished ->
                controller.removeInRange(since, until) { finished(it.map { rows -> rows.count }) }
            }, ::clearLibraryTabs, GeckoBrowsingDataStorage(::personalBrowsingStorageAvailable))
        }
    }
    private var library: BrowserLibrary? = null
    private var downloadReader: ((Uri, String) -> Unit)? = null
    private val memories = if (privateMode) null else MemoryInboxControls(activity)
    private val answers = if (privateMode) null else AttachedAskPanel(activity, ::navigate)
    private val ask = if (privateMode) null else AskControls(activity, ::finishQuestion, ::sendQuestion)
    private val chromePreferences = BrowserChromePreferences(activity)
    private val fullscreen = BrowserFullscreen(activity, privateMode)
    private var fullscreenPage: Page? = null
    private var pictureInPicture = false
    private val hiddenChrome = mutableMapOf<View, Int>()
    private var autoHidden = false
    private var wide = resources.configuration.screenWidthDp > WIDE_DP
    private var preferenceObserver: AutoCloseable? = null
    private var backRegistration: AutoCloseable? = null
    private var navigationDialog: AlertDialog? = null
    private val fullscreenControls = LinearLayout(activity).apply {
        visibility = GONE
        addView(button(R.string.browser_exit_fullscreen) { fullscreenPage?.browser?.exitFullScreen() })
        if (fullscreen.supportsPictureInPicture) {
            addView(button(R.string.browser_picture_in_picture) { fullscreen.enterPictureInPicture() })
        }
    }
    private var restoreFailed = false
    private val tabs = ManualTabs(
        restored = try {
            store?.load()
        } catch (_: IOException) {
            restoreFailed = true
            null
        },
        retainLastTab = !privateMode,
        save = { before, after ->
            store?.save(before, after)
            libraryTabTimes?.synchronize(before, after)
        },
        now = System::currentTimeMillis,
        startPage = startPage,
    )
    private var vacantPrivateId = tabs.snapshot.selected.takeIf { privateMode }
    private val preferences = TabPreferences(activity)
    private val handler = Handler(Looper.getMainLooper())
    private val style = TabSwitcherStyle(activity, privateMode)
    private var privateLocked = privateMode && initiallyLocked
    private var switcherOpen = showSwitcherInitially
    private var badgeProvider: TabBadgeProvider? = null
    private var sendToWeb: ((List<SelectedTab>) -> Unit)? = null
    private var tabSettingsOpener: (() -> Unit)? = null
    private var pageMenu: PopupMenu? = null
    private var movePending = false
    private val undoWindow = TabUndoWindow<PendingClose>(SystemClock::elapsedRealtime)
    private val undo: PendingClose? get() = undoWindow.retained
    private val expireUndo = Runnable { clearUndo() }
    private val faviconCache = TabFaviconCache()
    private var iconExtension: WebExtension? = null
    private var iconInstallStarted = false
    private val pages = mutableMapOf<String, Page>()
    private class CitedPages(val addresses: List<String>, var readingTab: String? = null)
    private val citedGroups = mutableMapOf<String, CitedPages>()
    private val popups = mutableListOf<Page>()
    private val viewport = FrameLayout(activity)
    private val revealToolbar = button(R.string.browser_show_toolbar) { setAutoHidden(false) }.apply {
        setBackgroundResource(android.R.color.transparent)
        contentDescription = resources.getString(R.string.browser_show_toolbar)
        text = ""
        visibility = GONE
    }
    private val slowLoad = button(R.string.browser_slow) { attached?.stop() }.apply {
        id = R.id.browser_slow_load
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val viewportArea = FrameLayout(activity).apply {
        addView(viewport, FrameParams(MATCH_PARENT, MATCH_PARENT))
        addView(revealToolbar, FrameParams(MATCH_PARENT, dp(48), Gravity.BOTTOM))
        addView(slowLoad, FrameParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM))
    }
    private val notices = TextView(activity).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val browserChrome = LinearLayout(activity).apply {
        orientation = VERTICAL
        if (privateLocked) visibility = INVISIBLE
    }
    private val switcher = TabSwitcher(activity, privateMode, preferences, tabs, SwitcherHost())
    private val undoMessage = style.text("", color = style.snackInk).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(style.dp(14), style.dp(8), style.dp(6), style.dp(8))
    }
    private val undoBar = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        background = style.surface(style.snack, radius = 14)
        addView(undoMessage, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(style.button(R.string.switcher_undo, style.snackInk) { undo?.let { restore(it.entry) } }.apply {
            id = R.id.tab_switcher_undo
        })
    }
    private val wideTabs = LinearLayout(activity)
    private val tabStrip = HorizontalScrollView(activity).apply {
        id = R.id.browser_tab_strip
        isHorizontalScrollBarEnabled = false
        addView(wideTabs)
    }
    private val findSlot = FrameLayout(activity)
    private var findBar: FindBar? = null
    private var attached: Page? = null
    private var lastForegroundTabId: String? = null
    private var closed = false
    private val privateLock = NewTabPrivateLock(
        enabled = { preferences.lockPrivateTabs },
        setEnabled = { preferences.setLockPrivateTabs(it) },
        unavailableReason = { preferences.lockPrivateTabsUnavailableReason },
    )
    private var newTabHooks = if (privateMode) NewTabHooks(privateTabLock = privateLock) else NewTabHooks()
    private val navigationRules = HostNavigationPolicy(resources.getString(R.string.browser_rule_unavailable))
    private val homePage = lazy {
        NewTabPage(activity, privateMode, history, ::openOmnibox, ::openHomeLink).apply {
            setHooks(newTabHooks)
        }
    }
    private val toolbar = BrowserToolbar(
        activity, privateMode,
        BrowserToolbar.Actions(
            edit = ::openOmnibox,
            siteInfo = ::showSiteInformation,
            reloadStop = ::reloadOrStop,
            back = { if (!backInTab()) leaveBrowser() },
            forward = { attached?.move(back = false) },
            history = ::showNavigationHistory,
            newTab = { openNewTab() },
            share = { attached?.actionAddress?.let(::share) },
            bookmark = ::bookmarkPage,
            ask = { if (privateMode) openNewTab() else showOmnibox(forAsk = true) },
            tabs = ::toggleTrayOrClosePopup,
            menu = ::openMenu,
            swipeTab = ::swipeTab,
            openTray = { openTabSwitcher() },
        ),
    )
    private val omnibox = OmniboxOverlay(
        activity, privateMode, chromePreferences, history, ::omniboxTabs, ::navigate, ::selectSuggestedTab, ::share,
        onDismiss = ::afterOmniboxDismissed,
        askActions = ask?.actions,
        onQueryChanged = { query -> ask?.update(addressBarInput(query)) },
    )

    data class SelectedTab(val id: String, val address: String)

    /** Read the current selection on a user-initiated handoff. Pop-ups and private pages stay local. */
    fun selectedPersonalTab(): SelectedTab? {
        if (privateMode || switcherOpen) return null
        val page = attached ?: return null
        return SelectedTab(page.tabId ?: return null, page.actionAddress ?: return null)
    }

    /** The phone supplies the transport for an already-attached owner-visible chat on the UI thread. */
    fun setAttachedAskChat(chat: AskChatTransport?) {
        if (privateMode || closed) return
        answers?.attach(chat)
        ask?.setAttached(chat != null)
    }

    fun setOmniboxHostHooks(hooks: OmniboxHostHooks) = omnibox.setHostHooks(hooks)

    fun setSuggestionProviders(providers: List<SuggestionProvider>) = omnibox.setSuggestionProviders(providers)

    fun setNewTabHooks(hooks: NewTabHooks) {
        if (closed) return
        newTabHooks = if (privateMode && hooks.privateTabLock == null) {
            NewTabHooks(voiceSearch = hooks.voiceSearch, privateTabLock = privateLock)
        } else hooks
        if (homePage.isInitialized()) homePage.value.setHooks(newTabHooks)
    }

    /** Only an explicitly kept summary crosses this boundary; history rows never do. */
    fun setKeptMemorySink(sink: KeptMemorySink?) {
        if (!closed) memories?.keptSink = sink
    }

    /** The host can supply an on-device Reader for saved PDFs in personal Downloads. */
    fun setDownloadReader(reader: ((Uri, String) -> Unit)?) {
        if (privateMode || closed) return
        downloadReader = reader
        library?.readerChanged()
    }

    /** Open the same personal Library used by the browser menu. */
    fun openLibrary(page: LibraryPage) {
        val store = history ?: return
        if (closed) return
        omnibox.dismiss()
        navigationDialog?.dismiss()
        hideFind()
        setAutoHidden(false)
        attached?.cancelOwnerInteraction()
        val current = library ?: BrowserLibrary(
            activity, store, checkNotNull(downloads), checkNotNull(browsingData), ::currentLibraryPage,
            openHere = { address ->
                if (switcherOpen) closeSwitcher()
                navigate(address)
            },
            openTabs = { openLibraryTabs(it) },
            openGroup = { name, addresses -> openLibraryTabs(addresses, name) },
            openPrivate = { PrivateTabsActivity.open(activity, it) },
            reader = { downloadReader },
            regeneratePdf = ::generateCurrentPdf,
            downloadContext = ::downloadContext,
            navigationRules = navigationRules,
        ).also { library = it }
        current.show(page)
    }

    /** The host menu can add the current personal page to the same Reading list. */
    fun addCurrentPageToReadingList() {
        val (address, title) = currentLibraryPage() ?: return
        history?.addReadingList(address, title) { result ->
            if (!closed) showNotice(if (result.isSuccess) R.string.library_added_to_reading_list else R.string.library_error)
        }
    }

    /** Quick delete uses the same policy as the Library confirmation. */
    fun clearData(range: ClearDataRange, types: Set<ClearDataType>, finished: (Result<ClearDataResult>) -> Unit) {
        val coordinator = if (closed) null else browsingData
        if (coordinator == null) finished(Result.failure(IllegalStateException("Personal browser is unavailable")))
        else coordinator.clearData(range, types, finished)
    }

    /** Adds host denials to the existing navigation policy; it cannot grant or relax a rule. */
    fun setNavigationRules(rules: BrowserNavigationRules?) {
        if (!closed) navigationRules.rules = rules
    }

    /** Presents an already-denied native navigation together with its technical rule reason. */
    fun showRuleBlockedPage(address: String, reason: String = resources.getString(R.string.browser_rule_detail)) {
        val page = attached?.takeUnless { closed || privateLocked || switcherOpen } ?: return
        val target = webAddress(address)?.toASCIIString() ?: return
        page.showFailure(BrowserFailure(BrowserError.RULE, target, reason = reason), retainsPage = true)
    }

    fun openOmnibox() = showOmnibox(forAsk = false)

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        pictureInPicture = enabled
        updateChrome()
    }

    init {
        answers?.statusChanged = omnibox::showAskStatus
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        isFocusableInTouchMode = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                if (fullscreenPage != null || pictureInPicture) view.setPadding(0, 0, 0, 0)
                else view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        val panes = FrameLayout(activity).apply {
            addView(browserChrome, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(switcher, FrameParams(MATCH_PARENT, MATCH_PARENT))
            addView(omnibox.view, FrameParams(MATCH_PARENT, MATCH_PARENT))
        }
        addView(panes, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(notices, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(undoBar, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = style.dp(12)
            marginEnd = style.dp(12)
            topMargin = style.dp(4)
            bottomMargin = style.dp(8)
        })
        browserChrome.apply {
            addView(toolbar.top, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(viewportArea, LayoutParams(MATCH_PARENT, 0, 1f))
            addView(fullscreenControls)
            extraControls.forEach(::addView)
            addView(findSlot)
            answers?.view?.let(::addView)
            addView(toolbar.bottom, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        updatePlacement()
        change { tabs.initialize() }
        if (restoreFailed) showNotice(R.string.tab_restore_failed)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        updatePlacement()
        preferenceObserver = chromePreferences.observeChromeChanges { updatePlacement() }
        if (!privateMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backRegistration = registerBack()
        }
    }

    override fun onDetachedFromWindow() {
        backRegistration?.close()
        backRegistration = null
        omnibox.dismiss()
        preferenceObserver?.close()
        preferenceObserver = null
        super.onDetachedFromWindow()
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    @Suppress("DEPRECATION")
    private fun registerBack(): AutoCloseable {
        val dispatcher = activity.onBackInvokedDispatcher
        val callback = OnBackInvokedCallback {
            if (!handleBack()) {
                activity.onBackPressed()
            }
        }
        // The canary host detaches the manual shell when it mounts its guarded page and sheets.
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        return AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && !event.isCanceled &&
            event.action == KeyEvent.ACTION_UP && handleBack()
        ) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updatePlacement()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width != oldWidth) post { if (!closed) updatePlacement() }
    }

    private fun updatePlacement() {
        wide = if (width > 0) width - paddingLeft - paddingRight > dp(WIDE_DP)
            else resources.configuration.screenWidthDp > WIDE_DP
        val position = effectiveAddressPosition()
        toolbar.place(position, chromePreferences.toolbarShortcut, wide, tabStrip)
        val slowParams = slowLoad.layoutParams as FrameParams
        val slowGravity = Gravity.CENTER_HORIZONTAL or
            (if (position == AddressBarPosition.TOP) Gravity.TOP else Gravity.BOTTOM)
        if (slowParams.gravity != slowGravity) {
            slowParams.gravity = slowGravity
            slowLoad.layoutParams = slowParams
        }
        renderWideTabs(tabs.snapshot)
        if (fullscreenPage != null || pictureInPicture) updateChrome() else updateToolbar()
    }

    private fun effectiveAddressPosition() = if (wide) AddressBarPosition.TOP else chromePreferences.addressBarPosition

    private fun startFaviconReader() {
        if (iconInstallStarted) return
        iconInstallStarted = true
        // BrowserPage has already opened its session on the normal foreground runtime.
        // Presentation can bind to that runtime, but cannot postpone or restart page creation.
        startIconReader({
            ManualTabIcons.install(activity, privateMode).accept({ extension ->
                handler.post {
                    if (!closed) {
                        iconExtension = extension
                        pages.values.forEach { it.bindFavicon() }
                    }
                }
            }, {})
        }, {})
    }

    /** The host can group Personal tabs from its UI thread. */
    val tabGroups: TabGroups? = if (privateMode) null else TabGroups { name, colour, badge ->
        check(!closed) { "Tabs are closed" }
        tabs.tabGroups.create(name, colour, badge).also { syncViews() }
    }

    /** Releases an empty group when its projected research tabs are closed. */
    fun releaseEmptyTabGroup(group: TabGroup) {
        if (privateMode || tabs.snapshot.groups.none { it.id == group.id } ||
            tabs.snapshot.tabs.any { it.groupId == group.id }
        ) return
        change { tabs.ungroup(group.id) }
    }

    /** Opens the owner's cited pages in the switcher through the normal Personal tab host. */
    fun openTabGroupAddresses(group: TabGroup, addresses: List<String>): Boolean {
        if (privateMode || closed || addresses.isEmpty() ||
            tabs.snapshot.groups.none { it.id == group.id }
        ) return false
        val valid = addresses.map { webAddress(it)?.toASCIIString() ?: return false }.distinct()
        openTabSwitcher()
        if (!switcherOpen) return false
        if (preferences.tabGroupsEnabled && valid.size <= MAX_TABS - tabs.snapshot.tabs.size) {
            return change { addGroupTabs(group.id, valid) }
        }

        // The report picker stays available when ordinary groups are hidden or the batch cannot fit.
        citedGroups[group.id] = CitedPages(valid)
        switcher.refresh()
        switcher.showCitedPages(group)
        return true
    }

    private fun addGroupTabs(groupId: String, addresses: List<String>): List<String> {
        val existing = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        tabs.openAddresses(addresses)
        val added = tabs.snapshot.tabs.mapNotNull { tab -> tab.id.takeUnless(existing::contains) }
        try {
            tabs.addToGroup(added, groupId)
        } catch (error: IOException) {
            try {
                tabs.removeForPrivate(added)
            } catch (rollback: IOException) {
                error.addSuppressed(rollback)
            }
            throw error
        }
        return added
    }

    fun setTabBadgeProvider(provider: TabBadgeProvider?) {
        if (privateMode || closed) return
        badgeProvider = provider
        switcher.refresh()
    }

    fun setSendTabsToWeb(send: ((List<SelectedTab>) -> Unit)?) {
        if (!privateMode && !closed) sendToWeb = send
    }

    /** B32 supplies the action for opening the host's Browser settings. */
    fun setTabSettingsOpener(open: (() -> Unit)?) {
        if (!privateMode && !closed) tabSettingsOpener = open
    }

    fun openTabSwitcher() {
        if (closed || popups.isNotEmpty() || fullscreenPage != null || pictureInPicture) return
        if (privateLocked) {
            switcherOpen = true
            return
        }
        if (!switcherOpen) {
            capturePreview(attached)
            attached?.cancelOwnerInteraction()
            hideFind()
            omnibox.dismiss()
            navigationDialog?.dismiss()
            pageMenu?.dismiss()
            setAutoHidden(false)
            attached?.tabId?.let { id ->
                change { tabs.touch(id) }
                libraryTabTimes?.noteUse(id)
            }
        }
        switcherOpen = true
        syncViews()
        pages.values.forEach { it.loadFavicon() }
    }

    fun onBackPressed(): Boolean = handleBack()

    /** Handles the focused UI first, then the current tab's navigation history. */
    fun handleBack(): Boolean {
        if (closed || privateLocked) return false
        if (omnibox.dismiss()) return true
        if (fullscreenPage != null) {
            leaveFullscreen()
            return true
        }
        if (switcherOpen) {
            if (switcher.onBackPressed()) return true
            if (tabs.snapshot.selected == null) return false
            closeSwitcher()
            return true
        }
        if (findBar != null) {
            hideFind()
            return true
        }
        return backInTab()
    }

    private fun backInTab(): Boolean {
        if (attached?.move(back = true) == true) return true
        val popup = popups.lastOrNull() ?: return false
        dismissPopup(popup)
        return true
    }

    private fun closeSwitcher() {
        switcherOpen = false
        pages.values.forEach { it.cancelFavicon() }
        syncViews()
    }

    private fun change(action: () -> Unit): Boolean {
        if (closed || privateLocked) return false
        val saved = try {
            action()
            notices.visibility = GONE
            true
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
            false
        }
        syncViews()
        return saved
    }

    private fun syncViews() {
        if (closed || privateLocked) return
        val snapshot = tabs.snapshot
        citedGroups.keys.removeAll { id -> snapshot.groups.none { it.id == id } }
        renderWideTabs(snapshot)
        prunePages()
        if (snapshot.selected == null) switcherOpen = true
        val covered = switcherOpen || omnibox.isShowing
        browserChrome.importantForAccessibility = if (covered) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        browserChrome.importantForAutofill = if (covered || privateMode) IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        else IMPORTANT_FOR_AUTOFILL_AUTO
        if (switcherOpen) {
            // Keep the current SurfaceView attached while the switcher's opaque layer covers it.
            switcher.show()
            switcher.refresh()
        } else {
            switcher.hide()
            browserChrome.visibility = VISIBLE
            val selected = snapshot.tabs.firstOrNull { it.id == snapshot.selected }
            val page = popups.lastOrNull() ?: selected?.let { tab ->
                pages.getOrPut(tab.id) { Page(tab.id, manualTabStartAddress(tab, startPage), tab.title) }
            }
            if (page != null) showPage(page)
        }
        updateUndo()
        updateToolbar()
    }

    private fun prunePages() {
        val openId = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        val retained = undo?.entry?.tabs?.map(ManualTab::id).orEmpty()
        if (attached?.tabId?.let { it !in openId } == true) detachPage()
        pages.forEach { (id, page) ->
            if (id in openId || id in retained) page.setRetainedForUndo(id !in openId)
        }
        (pages.keys - openId - retained.toSet()).forEach { id ->
            pages.remove(id)?.let(::closePage)
        }
    }

    private fun detachPage(retainOwner: ManualPageFeatures? = null) {
        val page = attached ?: return
        if (page.features !== retainOwner) page.cancelOwnerInteraction()
        leaveFullscreen()
        hideFind()
        viewport.removeAllViews()
        attached = null
    }

    private data class PendingClose(val entry: ClosedTabs, val label: Int)

    private fun rememberUndo(entry: ClosedTabs?, label: Int) {
        if (entry == null) return
        handler.removeCallbacks(expireUndo)
        val timeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                ?.getRecommendedTimeoutMillis(
                    UNDO_MILLIS.toInt(),
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
                        android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS,
                )?.toLong() ?: UNDO_MILLIS
        } else UNDO_MILLIS
        undoWindow.offer(PendingClose(entry, label), timeout)
        handler.postDelayed(expireUndo, timeout)
    }

    private fun clearUndo() {
        handler.removeCallbacks(expireUndo)
        undoWindow.clear()
        prunePages()
        updateUndo()
        // B7 ends the empty Private host. Keep the last page only for its Undo window,
        // then close the host so a later Private entry starts with a fresh session.
        if (!closed && privateMode && tabs.snapshot.tabs.isEmpty()) activity.finish()
    }

    private fun restore(entry: ClosedTabs) {
        if (closed || privateLocked) return
        var restored = false
        val saved = change {
            restored = tabs.restore(entry)
            if (restored && undo?.entry?.id == entry.id) clearUndo()
        }
        if (saved && !restored) showNotice(R.string.switcher_restore_capacity)
    }

    private fun updateUndo() {
        val pending = undoWindow.visible(privateLocked)
        undoBar.visibility = if (pending != null && fullscreenPage == null && !pictureInPicture && !omnibox.isShowing) {
            undoMessage.setText(pending.label)
            VISIBLE
        } else GONE
    }

    internal fun currentPrivateSystemOwner(): ManualPageFeatures? = attached?.takeIf {
        privateMode && !closed && !privateLocked && !switcherOpen && !it.released &&
            it.browser != null && !it.navigation.atNativeHome && it.failure == null
    }?.features

    internal fun refreshPrivateThumbnails() {
        if (!privateMode || !switcherOpen || !canRenderThumbnails()) return
        pages.forEach { (id, page) -> switcher.updatePreview(id, page.preview) }
    }

    internal fun setPrivateLocked(locked: Boolean, retainOwner: ManualPageFeatures? = null) {
        if (!privateMode || closed || privateLocked == locked) return
        privateLocked = locked
        if (!locked) {
            change { tabs.initialize() }
            pages.values.forEach { it.loadFavicon() }
            return
        }
        pageMenu?.dismiss()
        navigationDialog?.dismiss()
        switcher.hide()
        detachPage(retainOwner)
        omnibox.dismiss()
        browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        notices.visibility = GONE
        updateUndo()
        if (closed) return
        faviconCache.clear()
        (pages.values + popups).forEach { it.invalidatePreview(); it.clearFavicon() }
        browserChrome.visibility = INVISIBLE
        browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    internal fun openPrivateAddresses(addresses: List<String>): Set<Int> {
        if (!privateMode || closed || privateLocked) return emptySet()
        val valid = addresses.mapIndexedNotNull { index, address ->
            webAddress(address)?.toASCIIString()?.let { index to it }
        }
        if (valid.isEmpty()) return emptySet()
        val accepted = mutableSetOf<Int>()
        change {
            val vacant = tabs.snapshot.tabs.singleOrNull()?.takeIf { it.id == vacantPrivateId && it.address == null }
            val remaining = if (vacant != null) {
                val (index, address) = valid.first()
                // The invisible empty seed is disposable. All imported pages get their own live tab.
                pages.remove(vacant.id)?.let(::closePage)
                tabs.remember(vacant.id, address)
                tabs.touch(vacant.id)
                accepted.add(index)
                valid.drop(1)
            } else valid
            vacantPrivateId = null
            tabs.openAddresses(remaining.map { it.second }).mapTo(accepted) { remaining[it].first }
        }
        return accepted
    }

    internal fun setPrivateStartPage(address: String) {
        if (privateMode && !closed) startPage = webAddress(address)?.toASCIIString() ?: return
    }

    internal fun showPrivatePage() {
        if (privateMode && !closed) closeSwitcher()
    }

    private fun renderWideTabs(snapshot: TabSnapshot) {
        if (!wide) return
        wideTabs.removeAllViews()
        snapshot.tabs.forEachIndexed { index, tab ->
            val label = pages[tab.id]?.let(::pageTitle)?.takeUnless { it == resources.getString(R.string.tab_loading) }
                ?: if (tab.address == NATIVE_NEW_TAB_ADDRESS) resources.getString(R.string.new_tab)
                else tab.title.ifBlank { tab.host ?: tabNumber(index) }
            wideTabs.addView(tabButton(label, tab.id == snapshot.selected) {
                if (popups.isEmpty()) change { tabs.select(tab.id) }
            }.apply {
                maxWidth = dp(164)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        wideTabs.addView(button(R.string.new_tab) { openNewTab() }.apply {
            text = "+"
            contentDescription = resources.getString(if (privateMode) R.string.browser_new_private_tab else R.string.new_tab)
            isEnabled = snapshot.tabs.size + popups.size < MAX_TABS
        })
    }

    private fun tabNumber(index: Int) = resources.getString(
        if (privateMode) R.string.private_tab_number else R.string.personal_tab_number, index + 1,
    )

    private fun tabButton(label: String, selected: Boolean, click: () -> Unit) =
        button(R.string.new_tab, click).apply {
            text = label
            isSelected = selected
        }

    private fun showPage(page: Page) {
        if (attached !== page) {
            capturePreview(attached)
            attached?.cancelOwnerInteraction()
            leaveFullscreen()
            hideFind()
            navigationDialog?.dismiss()
            omnibox.dismiss()
            setAutoHidden(false, animate = false)
            page.scroll.resetMovement()
            attached = page
            if (!privateMode && page.tabId != null) {
                val previous = lastForegroundTabId
                if (previous != null && previous != page.tabId) libraryTabTimes?.noteUse(page.tabId)
                lastForegroundTabId = page.tabId
            }
            renderPage(page)
        }
        updateToolbar()
        if (privateMode) onSystemOwnerReady()
    }

    private fun renderPage(page: Page) {
        viewport.removeAllViews()
        val failure = page.failure
        when {
            failure != null -> viewport.addView(
                browserErrorPage(activity, failure) { if (attached === page) actOnError(page, failure) },
                FrameParams(MATCH_PARENT, MATCH_PARENT),
            )
            page.navigation.atNativeHome -> viewport.addView(homePage.value, FrameParams(MATCH_PARENT, MATCH_PARENT))
            else -> {
                val browser = page.browser ?: page.open()
                if (page.failure != null || page.navigation.atNativeHome) {
                    // The initial Gecko load may deny synchronously and render native UI.
                    // Re-check after open so the engine view cannot cover that result.
                    renderPage(page)
                } else if (browser != null) {
                    viewport.addView(browser.view, FrameParams(MATCH_PARENT, MATCH_PARENT))
                    if (page.tabId != null) startFaviconReader()
                } else {
                    page.title = resources.getString(R.string.tab_open_failed)
                    viewport.addView(button(R.string.tab_retry) { renderPage(page) },
                        FrameParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
                }
            }
        }
        updateTitle(page)
        updateToolbar()
    }

    private fun openNewTab(address: String? = null) {
        if (closed || privateLocked || tabs.snapshot.tabs.size + popups.size >= MAX_TABS) return
        popups.firstOrNull()?.let(::dismissPopup)
        val current = tabs.snapshot.selected
        if (!change { tabs.open(nativeHome = true) } || current == tabs.snapshot.selected) return
        vacantPrivateId = null
        closeSwitcher()
        if (address == null) openOmnibox() else navigate(address)
    }

    private fun openHomeLink(address: String, destination: NewTabDestination) {
        when (destination) {
            NewTabDestination.CURRENT_TAB -> navigate(address)
            NewTabDestination.NEW_TAB -> openNewTab(address)
            NewTabDestination.PRIVATE_TAB -> PrivateTabsActivity.open(activity, address)
        }
    }

    private fun swipeTab(direction: Int) {
        if (popups.isEmpty() && !switcherOpen && !omnibox.isShowing) change { tabs.selectAdjacent(direction) }
    }

    private fun toggleTrayOrClosePopup() {
        val popup = popups.lastOrNull()
        if (popup != null) dismissPopup(popup)
        else openTabSwitcher()
    }

    private fun showOmnibox(forAsk: Boolean) {
        if (closed || privateLocked || switcherOpen || attached == null || omnibox.isShowing) return
        if (fullscreenPage != null || pictureInPicture) return
        hideFind()
        setAutoHidden(false)
        browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        omnibox.showAskStatus(answers?.status)
        omnibox.show(if (forAsk) null else attached?.displayAddress, effectiveAddressPosition(), toolbar.address)
        if (forAsk) findViewById<EditText>(R.id.browser_address)?.apply {
            setText(ASK_PREFIX)
            setSelection(text.length)
        }
        updateUndo()
    }

    private fun afterOmniboxDismissed() {
        if (!privateLocked && !switcherOpen) {
            browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (!privateMode) browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_AUTO
        }
        ask?.hide()
        updateUndo()
    }

    private fun omniboxTabs(): List<OmniboxTab> = tabs.snapshot.tabs.mapIndexed { index, row ->
        val page = pages[row.id]
        val address = if (page == null) manualTabStartAddress(row, startPage) else page.actionAddress
        val web = address?.let { webAddress(it)?.toASCIIString() }
        val title = when {
            page != null -> pageTitle(page)
            address == null -> newTabTitle()
            web == null -> tabNumber(index)
            else -> row.title
        }
        OmniboxTab(row.id, web, title, privateMode)
    }

    private fun selectSuggestedTab(id: String) {
        if (closed || privateLocked || tabs.snapshot.tabs.none { it.id == id }) return
        omnibox.dismiss()
        popups.firstOrNull()?.let(::dismissPopup)
        change { tabs.select(id) }
    }

    private fun sendQuestion(question: String) {
        if (closed || privateMode || !activity.hasWindowFocus()) return
        answers?.send(question) { finishQuestion(question) }
    }

    private fun finishQuestion(question: String) {
        if (!closed && omnibox.isShowing) {
            val field = findViewById<EditText>(R.id.browser_address)
            val draft = field?.text?.toString()?.removePrefix(ASK_PREFIX)?.trim()
            if (draft == question) omnibox.dismiss()
        }
    }

    private fun navigate(location: String) {
        val target = webAddress(location)?.toASCIIString() ?: return
        val page = attached ?: return
        if (closed || privateLocked || switcherOpen) return
        vacantPrivateId = null
        page.tabId?.let { id ->
            change { tabs.touch(id) }
            libraryTabTimes?.noteUse(id)
        }
        omnibox.dismiss()
        hideFind()
        setAutoHidden(false)
        page.navigate(target)
    }

    private fun reloadOrStop() {
        val page = attached ?: return
        if (page.isLoading) {
            page.stop()
        } else {
            val failure = page.failure
            if (failure != null) {
                if (failure.isRetryable()) failure.address?.let(::navigate)
            } else {
                hideFind()
                page.browser?.let { browser ->
                    page.tabId?.let { libraryTabTimes?.noteUse(it) }
                    browser.reload()
                }
            }
        }
    }

    private fun actOnError(page: Page, failure: BrowserFailure) {
        when (failure.type) {
            BrowserError.OFFLINE, BrowserError.DNS, BrowserError.NETWORK -> failure.address?.let(::navigate)
            BrowserError.CERTIFICATE -> showSiteInformation()
            BrowserError.RULE, BrowserError.SAFE_BROWSING -> if (!page.move(back = true)) page.showHome()
        }
    }

    private fun BrowserFailure.isRetryable() = type in setOf(BrowserError.OFFLINE, BrowserError.DNS, BrowserError.NETWORK)

    private fun showNavigationHistory(back: Boolean): Boolean {
        val page = attached ?: return false
        val entries = page.navigation.list(back, resources.getString(R.string.new_tab))
        if (entries.isEmpty()) return false
        val labels = entries.map { entry ->
            val address = geckoWebAddress(entry.address)?.toASCIIString()
            entry.title.ifBlank { address ?: resources.getString(R.string.tab_loading) }
        }.toTypedArray()
        showNavigationDialog(AlertDialog.Builder(activity)
            .setTitle(if (back) R.string.browser_back_history else R.string.browser_forward_history)
            .setItems(labels) { _, index -> if (attached === page) page.jump(entries[index]) }
            .setNegativeButton(android.R.string.cancel, null)
            .create())
        return true
    }

    private fun showSiteInformation() {
        val page = attached ?: return
        val address = page.displayAddress ?: return
        val host = browserDisplayAddress(address)?.first ?: return
        val state = resources.getString(page.siteStatus)
        showNavigationDialog(AlertDialog.Builder(activity)
            .setTitle(R.string.browser_site_info_title)
            .setMessage("$host\n$state")
            .setPositiveButton(android.R.string.ok, null)
            .create())
    }

    private fun showNavigationDialog(dialog: AlertDialog) {
        navigationDialog?.dismiss()
        navigationDialog = dialog
        dialog.setOnDismissListener { if (navigationDialog === dialog) navigationDialog = null }
        // Dialogs own their windows and do not inherit the Private Activity's capture protection.
        if (privateMode) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun bookmarkPage() {
        val page = attached ?: return
        page.actionAddress?.let { historyControls?.saveBookmark(it, page.title) }
    }

    private fun openMenu(anchor: View) {
        if (privateLocked || switcherOpen) return
        val page = attached ?: return
        val browser = page.browser.takeUnless { page.navigation.atNativeHome || page.failure != null }
        pageMenu?.dismiss()
        PopupMenu(activity, anchor).apply {
            pageMenu = this
            setOnDismissListener { if (pageMenu === this) pageMenu = null }
            menu.add(if (privateMode) R.string.browser_new_private_tab else R.string.new_tab)
                .setEnabled(tabs.snapshot.tabs.size + popups.size < MAX_TABS)
                .setOnMenuItemClickListener { openNewTab(); true }
            if (!privateMode && openPrivate != null) {
                menu.add(R.string.private_tabs).setOnMenuItemClickListener {
                    openPrivate.invoke()
                    true
                }
            }
            if (historyControls != null) {
                menu.add(R.string.history_save_bookmark).setEnabled(page.actionAddress != null)
                    .setOnMenuItemClickListener { if (attached === page) bookmarkPage(); true }
                menu.add(R.string.history_visits).setOnMenuItemClickListener { openLibrary(LibraryPage.HISTORY); true }
                menu.add(R.string.history_bookmarks).setOnMenuItemClickListener { openLibrary(LibraryPage.BOOKMARKS); true }
                menu.add(R.string.library_reading_list).setOnMenuItemClickListener { openLibrary(LibraryPage.READING_LIST); true }
                menu.add(R.string.library_downloads).setOnMenuItemClickListener { openLibrary(LibraryPage.DOWNLOADS); true }
            }
            answers?.let { panel ->
                menu.add(R.string.ask_pinned_answers).setOnMenuItemClickListener { panel.showPins(); true }
            }
            if (browser != null || page.failure?.isRetryable() == true) {
                menu.add(if (page.isLoading) R.string.browser_stop_loading else R.string.reload_page)
                    .setOnMenuItemClickListener { if (attached === page) reloadOrStop(); true }
            }
            if (browser != null) {
                menu.add(R.string.desktop_site).setCheckable(true).setChecked(browser.desktopSite)
                    .setOnMenuItemClickListener {
                        if (attached === page) {
                            hideFind()
                            browser.setDesktopSite(!browser.desktopSite)
                        }
                        true
                    }
                menu.add(R.string.find_in_page).setOnMenuItemClickListener {
                    if (attached === page) showFind(browser)
                    true
                }
            }
            menu.add(R.string.share_page).setEnabled(page.actionAddress != null).setOnMenuItemClickListener {
                if (attached === page) page.actionAddress?.let(::share)
                true
            }
            if (browser != null && fullscreen.supportsPictureInPicture) {
                menu.add(R.string.browser_picture_in_picture).setOnMenuItemClickListener {
                    if (attached === page) fullscreen.enterPictureInPicture()
                    true
                }
            }
            memories?.let { controls ->
                menu.add(R.string.memory_browsing).setOnMenuItemClickListener { controls.open(); true }
            }
            if (history != null) {
                menu.add(R.string.library_add_to_reading_list).setEnabled(page.actionAddress != null).setOnMenuItemClickListener {
                    if (attached === page) addCurrentPageToReadingList()
                    true
                }
                menu.add(R.string.library_save_offline).setEnabled(page.actionAddress != null).setOnMenuItemClickListener {
                    if (attached === page) saveCurrentPageForOfflineReading()
                    true
                }
            }
            menu.add(R.string.browser_back_to_workspace).setOnMenuItemClickListener { leaveBrowser(); true }
            show()
        }
    }

    private fun currentLibraryPage(): Pair<String, String>? {
        if (privateMode || closed || switcherOpen) return null
        val page = attached ?: return null
        return (page.actionAddress ?: return null) to page.title
    }

    private fun personalBrowsingStorageAvailable(): Boolean {
        if (privateMode || closed) return false
        if ((pages.values + popups).any { (it.browser?.view as? GeckoView)?.session?.isOpen == true }) return true
        // Native New Tab can be the only restored page. Start the Personal runtime without loading a site.
        return try {
            profiles.openPersonal(activity, BLANK) { }.close()
            true
        } catch (_: IOException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun downloadContext(address: String): GeckoSession? {
        if (privateMode || closed) return null
        val origin = downloadOrigin(address) ?: return null
        val active = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        return (listOfNotNull(attached) + pages.values + popups).asSequence()
            .filter { (it.tabId == null || it.tabId in active) && it.actionAddress?.let(::downloadOrigin) == origin }
            .mapNotNull { (it.browser?.view as? GeckoView)?.session }
            .firstOrNull { it.isOpen }
    }

    private fun openLibraryTabs(addresses: List<String>, groupName: String? = null): Int {
        if (privateMode || closed) return 0
        val targets = addresses.mapNotNull { webAddress(it)?.toASCIIString() }
        if (targets.isEmpty() || tabs.snapshot.tabs.size >= MAX_TABS) return 0
        popups.firstOrNull()?.let(::dismissPopup)
        val existing = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        var opened = 0
        val saved = change {
            opened = tabs.openAddresses(targets).size
            if (groupName != null && opened > 0) {
                val ids = tabs.snapshot.tabs.map(ManualTab::id).filterNot(existing::contains)
                val colours = TabGroupColour.entries
                tabs.createGroup(groupName, colours[tabs.snapshot.groups.size % colours.size], ids)
            }
        }
        if (opened > 0 && switcherOpen) closeSwitcher()
        if (saved && opened in 1 until targets.size) {
            notices.text = resources.getString(R.string.library_tabs_partially_opened, opened, targets.size)
            notices.visibility = VISIBLE
        }
        return opened
    }

    private fun clearLibraryTabs(since: Long, until: Long): Int {
        check(!closed)
        val before = tabs.snapshot.tabs
        val removing = libraryTabTimes?.inWindow(before, since, until).orEmpty()
        if (removing.isEmpty()) return 0
        if (tabs.snapshot.selected in removing) popups.firstOrNull()?.let(::dismissPopup)
        try {
            // Use the tray's non-recording removal so deleted tabs cannot be reopened from Recently closed.
            tabs.removeForPrivate(removing)
        } finally {
            val replacement = tabs.snapshot.tabs.singleOrNull()
            if (replacement != null && before.none { it.id == replacement.id }) {
                pages[replacement.id] = Page(replacement.id)
            }
            syncViews()
        }
        return removing.size
    }

    private fun generateCurrentPdf(address: String, finished: (Result<InputStream>) -> Unit) {
        val normalized = webAddress(address)?.toASCIIString()
        val active = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        val page = (listOfNotNull(attached) + pages.values).firstOrNull {
            (it.tabId == null || it.tabId in active) && normalized != null && it.actionAddress == normalized
        }
        val session = (page?.browser?.view as? GeckoView)?.session
        if (privateMode || closed || page == null || session?.isOpen != true) {
            finished(Result.failure(IOException("Open the original page before trying again")))
            return
        }
        val revision = page.navigationRevision
        try {
            session.saveAsPdf().accept({ body ->
                if (body == null) finished(Result.failure(IOException("No PDF was produced")))
                else if (closed || !session.isOpen || page.actionAddress != normalized || page.navigationRevision != revision) {
                    BrowserDownloads.discard(body)
                    finished(Result.failure(IOException("The page changed during saving")))
                } else finished(Result.success(body))
            }, { error -> finished(Result.failure(error ?: IOException("Could not create a PDF"))) })
        } catch (error: RuntimeException) {
            finished(Result.failure(error))
        }
    }

    private fun saveCurrentPageForOfflineReading() {
        val (address, title) = currentLibraryPage() ?: return
        val controller = downloads ?: return
        DownloadController.requestLegacyStorage(activity) { allowed ->
            if (!allowed || closed) return@requestLegacyStorage
            generateCurrentPdf(address) { pdf ->
                pdf.onSuccess { body ->
                    controller.requestNotifications(activity)
                    controller.enqueuePagePdf(address, title, body) { result ->
                        if (!closed) showNotice(if (result.isSuccess) R.string.library_offline_saved else R.string.library_error)
                    }
                }.onFailure { if (!closed) showNotice(R.string.library_error) }
            }
        }
    }

    private fun share(location: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, location)
        try {
            activity.startActivity(Intent.createChooser(send, null))
        } catch (_: ActivityNotFoundException) {
            showNotice(R.string.share_unavailable)
        }
    }

    private fun showFind(browser: BrowserPage) {
        hideFind()
        omnibox.dismiss()
        val bar = FindBar(activity, browser, ::hideFind)
        findBar = bar
        findSlot.addView(bar)
        bar.focusQuery()
    }

    private fun hideFind() {
        findBar?.close()
        findBar = null
        findSlot.removeAllViews()
    }

    private fun openPopup(opener: Page, location: String, create: (BrowserPage.Events) -> BrowserPage): BrowserPage? {
        if (closed || privateLocked || switcherOpen || attached !== opener || !activity.hasWindowFocus()) return null
        if (opener.navigation.atNativeHome || opener.failure != null) return null
        if (location.isNotEmpty() && location != BLANK && webAddress(location) == null) return null
        if (tabs.snapshot.tabs.size + popups.size >= MAX_TABS) {
            showNotice(R.string.popup_capacity)
            return null
        }
        val popup = Page()
        val child = try {
            create(popup)
        } catch (_: IllegalStateException) {
            showNotice(R.string.tab_open_failed)
            return null
        }
        popup.bind(child)
        popups.add(popup)
        showPage(popup)
        return child
    }

    private fun dismissPopup(popup: Page) {
        val index = popups.indexOf(popup)
        if (index < 0) return
        while (popups.size > index) closePage(popups.removeAt(popups.lastIndex))
        if (!closed && !privateLocked) syncViews()
    }

    private fun closePage(page: Page) {
        if (attached === page) {
            detachPage()
        }
        page.release()
        page.features.close()
        if (privateMode) onSystemOwnerInvalidated(page.features)
        page.closeBrowser()
    }

    private fun leaveBrowser() {
        if (privateMode) leavePrivate() else if (!activity.isFinishing) activity.finish()
    }

    private fun leaveFullscreen() {
        val page = fullscreenPage ?: return
        fullscreenPage = null
        page.browser?.exitFullScreen()
        fullscreen.show(false)
        updateChrome()
    }

    private fun updateChrome() {
        val hide = fullscreenPage != null || pictureInPicture
        if (hide) {
            for (index in 0 until browserChrome.childCount) {
                val child = browserChrome.getChildAt(index)
                if (child === viewportArea || child === fullscreenControls) continue
                hiddenChrome.putIfAbsent(child, child.visibility)
                child.visibility = GONE
            }
        } else {
            hiddenChrome.forEach { (view, visibility) -> view.visibility = visibility }
            hiddenChrome.clear()
            toolbar.updateCollapse(autoHidden, animate = false)
        }
        fullscreenControls.visibility = if (fullscreenPage != null && !pictureInPicture) VISIBLE else GONE
        if (hide) notices.visibility = GONE
        updateUndo()
        updateToolbar()
        requestApplyInsets()
    }

    private fun setAutoHidden(hide: Boolean, animate: Boolean = true) {
        if (hide && (privateLocked || switcherOpen || omnibox.isShowing || fullscreenPage != null)) return
        if (autoHidden == hide) return
        autoHidden = hide
        if (fullscreenPage == null && !pictureInPicture) toolbar.updateCollapse(hide, animate)
        updateToolbar()
    }

    private fun updateToolbar() {
        val page = attached
        val address = page?.actionAddress
        val loading = page?.isLoading == true
        toolbar.render(
            ToolbarState(
                address = page?.displayAddress,
                searchTerms = page?.displayAddress?.let(chromePreferences::searchTerms),
                siteStatus = page?.siteStatus ?: R.string.browser_site_info_title,
                backHistory = page?.navigation?.canMove(back = true) == true,
                forward = page?.navigation?.canMove(back = false) == true,
                tabCount = tabs.snapshot.tabs.size,
                popup = popups.isNotEmpty(),
                trayOpen = switcherOpen,
                capacity = tabs.snapshot.tabs.size + popups.size < MAX_TABS,
                canBookmark = address != null && historyControls != null,
                canShare = address != null,
                canReload = page?.canReload == true,
                loading = loading,
                progress = page?.loadProgress ?: 0,
            ),
        )
        val showChrome = fullscreenPage == null && !pictureInPicture
        revealToolbar.visibility = if (showChrome && autoHidden) VISIBLE else GONE
        slowLoad.visibility = if (showChrome && page?.isSlow == true) VISIBLE else GONE
    }

    private fun pageTitle(page: Page): String {
        page.failure?.let { return resources.getString(it.type.title) }
        return if (page.navigation.atNativeHome) newTabTitle() else page.title
    }

    private fun newTabTitle() =
        resources.getString(if (privateMode) R.string.browser_new_private_tab else R.string.new_tab)

    private fun updateTitle(page: Page) {
        if (!privateMode && !privateLocked) activity.title = pageTitle(page)
        if (wide) renderWideTabs(tabs.snapshot)
    }

    private fun showNotice(message: Int) {
        if (closed || privateLocked) return
        notices.setText(message)
        notices.visibility = VISIBLE
    }

    private fun button(label: Int, action: () -> Unit) = Button(activity).apply {
        setText(label)
        isAllCaps = false
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setOnClickListener { action() }
    }

    // The host supplies this optional manifest permission. Check it before reading the network.
    @SuppressLint("MissingPermission")
    private fun offline(): Boolean {
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return try {
            activity.getSystemService(ConnectivityManager::class.java)?.let { it.activeNetwork == null } ?: false
        } catch (_: SecurityException) {
            false
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        navigationRules.close()
        preferenceObserver?.close()
        preferenceObserver = null
        backRegistration?.close()
        backRegistration = null
        navigationDialog?.dismiss()
        omnibox.close()
        library?.close()
        library = null
        downloadReader = null
        historyControls?.close()
        memories?.close()
        answers?.close()
        ask?.hide()
        pageMenu?.dismiss()
        switcher.hide()
        handler.removeCallbacksAndMessages(null)
        faviconCache.close()
        undoWindow.clear()
        leaveFullscreen()
        hideFind()
        popups.asReversed().forEach(::closePage)
        popups.clear()
        pages.values.forEach(::closePage)
        pages.clear()
        // An unvisited, in-memory citation list has no durable browser pages to restore.
        citedGroups.keys.filter { id -> tabs.snapshot.tabs.none { it.groupId == id } }.forEach { id ->
            runCatching { tabs.ungroup(id) }
        }
        citedGroups.clear()
        store?.close()
    }

    private inner class Page(
        val tabId: String? = null,
        private var initialAddress: String? = null,
        initialTitle: String = "",
    ) : BrowserPage.Events {
        val features = ManualPageFeatures(
            activity, privateMode,
            sourceSession = downloadOwner.let { owner -> { address -> owner.get()?.downloadContext(address) } },
            navigationRules = navigationRules,
        ) {
            !closed && !privateLocked && !switcherOpen && attached === this && !navigation.atNativeHome && failure == null
        }
        private val media = TabMediaDelegate(features.media) { engine ->
            if (!privateMode) MediaPlaybackService.clear(engine)
        }
        override val promptDelegate get() = features.prompts
        override val permissionDelegate get() = features.permissions
        override val mediaSessionDelegate get() = media
        val navigation = NavigationState().apply {
            hasNativeHome = initialAddress == null && tabId != null
            atNativeHome = hasNativeHome
        }
        val scroll = ChromeScroll(dp(16))
        var browser: BrowserPage? = null
            private set
        private var gecko: GeckoChromeSession? = null
        private val visits = history?.let { store ->
            HistoryVisits(store) { if (!closed) showNotice(R.string.history_unavailable) }
        }
        var title: String = initialTitle.ifBlank { resources.getString(R.string.tab_loading) }
        var location: String? = null
            private set
        var navigationRevision = 0L
            private set
        private val tabActivity = LibraryTabActivity { tabId?.let { libraryTabTimes?.noteUse(it) } }
        private var pendingAddress: String? = initialAddress
        private var security: GeckoSession.ProgressDelegate.SecurityInformation? = null
        private var loadStarted: Long? = null
        var loadProgress = 0
            private set
        var failure: BrowserFailure? = null
            private set
        private var failureRetainsPage = false
        private val slowNotice = Runnable { if (attached === this) updateToolbar() }

        val displayAddress: String?
            get() = failure?.address ?: if (navigation.atNativeHome) null else pendingAddress ?: location
        val actionAddress: String?
            get() = location?.takeIf { !navigation.atNativeHome && failure == null && !it.startsWith("file:") }
        val isLoading get() = loadStarted != null && failure == null && !navigation.atNativeHome
        val isSlow get() = loadStarted?.let { isLoading && SystemClock.elapsedRealtime() - it >= SLOW_LOAD_MS } == true
        val canReload get() = failure?.let { it.isRetryable() && it.address != null }
            ?: (browser != null && !navigation.atNativeHome)
        val siteStatus: Int
            get() {
                val address = displayAddress ?: return R.string.browser_site_info_title
                if (address.startsWith("file:")) return R.string.browser_site_file
                if (failure != null || !address.startsWith("https:")) return R.string.browser_connection_insecure
                if (pendingAddress != null && pendingAddress != location) return R.string.browser_connection_checking
                val current = security ?: return R.string.browser_connection_checking
                return if (current.isSecure && !current.isException) R.string.browser_connection_secure
                    else R.string.browser_connection_insecure
            }

        var preview: Bitmap? = null
        var previewGeneration = 0
        var released = false
        var painted = false
        var icon: Bitmap? = null
            private set
        private var iconConnection: TabIconConnection? = null
        private var retainedForUndo = false
        private var previousSuspendMedia: Boolean? = null

        fun setRetainedForUndo(retained: Boolean) {
            if (retainedForUndo == retained) return
            retainedForUndo = retained
            media.setRetained(retained)
            val session = (browser?.view as? GeckoView)?.session
            if (retained) {
                cancelOwnerInteraction()
                if (session != null) {
                    previousSuspendMedia = session.settings.suspendMediaWhenInactive
                    session.settings.setSuspendMediaWhenInactive(true)
                    session.setActive(false)
                }
            } else {
                previousSuspendMedia?.let { session?.settings?.setSuspendMediaWhenInactive(it) }
                previousSuspendMedia = null
            }
        }

        fun cancelOwnerInteraction() {
            features.unselect()
            if (privateMode) onSystemOwnerInvalidated(features)
        }

        fun invalidatePreview() {
            previewGeneration++
            preview = null
            tabId?.let { switcher.updatePreview(it, null) }
        }

        fun release() {
            released = true
            media.setRetained(true)
            invalidatePreview()
            iconConnection?.close()
            iconConnection = null
            icon = null
        }

        fun loadFavicon() {
            if (icon == null && !navigation.atNativeHome && failure == null) iconConnection?.read()
        }

        fun cancelFavicon() {
            iconConnection?.suspend()
        }

        fun clearFavicon() {
            cancelFavicon()
            icon = null
            tabId?.let { switcher.updateFavicon(it, null) }
        }

        fun bindFavicon() {
            if (released || iconConnection != null) return
            val session = (browser?.view as? GeckoView)?.session ?: return
            val extension = iconExtension ?: return
            iconConnection = TabIconConnection(session, extension, faviconCache,
                allowed = { switcherOpen && !closed && !released && !privateLocked && !retainedForUndo },
                canRead = { document ->
                    !closed && !released && !privateLocked &&
                        webAddress(document)?.toASCIIString()?.substringBefore('#') == location?.substringBefore('#')
                },
                ready = { bitmap ->
                    icon = bitmap
                    tabId?.let { id -> switcher.updateFavicon(id, bitmap) }
                },
            )
        }

        fun open(): BrowserPage? {
            val address = initialAddress ?: return null
            return try {
                val page = if (privateMode) profiles.openPrivate(activity, address, this)
                    else profiles.openPersonal(activity, address, this)
                bind(page)
                page
            } catch (_: IllegalStateException) {
                null
            } catch (_: IOException) {
                null
            }
        }

        fun bind(page: BrowserPage) {
            browser = page
            val view = page.view as GeckoView
            AndroidPasswordFilling.configure(view, personal = !privateMode)
            bindFavicon()
            gecko = GeckoChromeSession(
                checkNotNull(view.session), navigation,
                changed = { if (attached === this) updateToolbar() },
                progressChanged = { percent ->
                    loadProgress = percent
                    if (attached === this) updateToolbar()
                },
                security = { info ->
                    security = info
                    if (attached === this) updateToolbar()
                },
                scroll = { scrollY ->
                    val hide = scroll.update(scrollY)
                    if (hide != null && attached === this) setAutoHidden(hide)
                },
                overscroll = {
                    if (attached === this && autoHidden && scroll.scrollingDown) setAutoHidden(false)
                },
                loadError = { failedAddress, error ->
                    val target = failedAddress?.let { geckoWebAddress(it)?.toASCIIString() } ?: displayAddress
                    showFailure(BrowserFailure(BrowserError.fromGecko(error, offline()), target, error.code))
                },
            )
        }

        fun navigate(address: String) {
            val wasHome = navigation.atNativeHome
            val hadFailure = failure != null
            cancelOwnerInteraction()
            failure = null
            failureRetainsPage = false
            if (wasHome) {
                closeBrowser()
                navigation.resetWebHistory()
                navigation.atNativeHome = false
                location = null
                title = resources.getString(R.string.tab_loading)
            }
            invalidatePreview()
            pendingAddress = address
            // A first load can be denied by the host. Only a committed location replaces the snapshot.
            val live = browser
            if (live == null) initialAddress = address else live.navigate(address)
            if (attached !== this) return
            if (wasHome || hadFailure || browser == null) renderPage(this)
            else updateToolbar()
        }

        fun move(back: Boolean): Boolean {
            if (back && failureRetainsPage) {
                failure = null
                failureRetainsPage = false
                pendingAddress = null
                if (!navigation.hasWebPage) showHome()
                else if (attached === this) renderPage(this)
                return true
            }
            if (!navigation.canMove(back)) return false
            when {
                navigation.atNativeHome -> {
                    val first = navigation.firstForwardEntryFromHome()
                    navigation.atNativeHome = false
                    if (first != null && first.index != navigation.currentIndex) {
                        pendingAddress = first.address
                        gecko?.jump(first.index)
                    } else {
                        remember(location)
                        rememberTitle()
                    }
                    if (attached === this) renderPage(this)
                }
                back && !navigation.canGoBack -> showHome()
                else -> {
                    val hadFailure = failure != null
                    failure = null
                    pendingAddress = null
                    hideFind()
                    setAutoHidden(false)
                    if (back) gecko?.back() else gecko?.forward()
                    if (hadFailure && attached === this) renderPage(this)
                }
            }
            return true
        }

        fun jump(entry: NavigationState.Entry) {
            if (entry.isHome) {
                showHome()
                return
            }
            if (entry !in navigation.entries) return
            failure = null
            failureRetainsPage = false
            pendingAddress = null
            hideFind()
            setAutoHidden(false)
            navigation.atNativeHome = false
            gecko?.jump(entry.index)
            if (attached === this) renderPage(this)
        }

        fun showHome() {
            cancelOwnerInteraction()
            hideFind()
            setAutoHidden(false)
            if (isLoading) stop()
            navigation.hasNativeHome = true
            navigation.atNativeHome = true
            if (failure != null) {
                closeBrowser()
                navigation.resetWebHistory()
            }
            failure = null
            failureRetainsPage = false
            invalidatePreview()
            clearFavicon()
            remember(NATIVE_NEW_TAB_ADDRESS)
            if (attached === this) renderPage(this)
        }

        fun showFailure(newFailure: BrowserFailure, retainsPage: Boolean = false) {
            failure = newFailure
            failureRetainsPage = retainsPage
            finishLoad()
            cancelOwnerInteraction()
            invalidatePreview()
            clearFavicon()
            if (switcherOpen) switcher.refresh()
            if (attached === this) {
                hideFind()
                setAutoHidden(false)
                renderPage(this)
            }
        }

        fun stop() {
            gecko?.stop()
            pendingAddress = null
            finishLoad()
            if (attached === this) updateToolbar()
        }

        private fun finishLoad() {
            loadStarted = null
            removeCallbacks(slowNotice)
        }

        fun closeBrowser() {
            finishLoad()
            iconConnection?.close()
            iconConnection = null
            icon = null
            painted = false
            gecko?.close()
            gecko = null
            browser?.close()
            browser = null
        }

        override fun onTitle(title: String) {
            if (failure != null || navigation.atNativeHome || title.isBlank()) return
            this.title = title
            visits?.onTitle(title)
            if (attached === this) updateTitle(this)
            if (privateLocked || released) return
            rememberTitle()
            if (switcherOpen) switcher.refresh()
        }

        private fun rememberTitle() {
            val id = tabId ?: return
            if (navigation.atNativeHome || failure != null) return
            val address = location
            if (store != null && address != startPage && (address == null || store.addressFor(address) == null)) return
            rememberMetadata { tabs.rememberTitle(id, title) }
        }

        override fun onLocation(location: String) {
            if (location == GeckoChromeSession.ERROR_DOCUMENT || failure != null) return
            val address = geckoWebAddress(location)?.toASCIIString()
                ?: location.takeIf { it.startsWith("file:") }
            val changed = this.location != address
            this.location = address
            pendingAddress = null
            if (address != null) navigation.hasWebPage = true
            if (changed) {
                invalidatePreview()
                clearFavicon()
                cancelOwnerInteraction()
                if (!released && !retainedForUndo) tabActivity.locationChanged(address != null)
            }
            visits?.onLocation(location)
            if (privateLocked || released) return
            if (attached === this) {
                if (changed) hideFind()
                updateToolbar()
            }
            if (!navigation.atNativeHome && location != BLANK) remember(address?.takeUnless { it.startsWith("file:") })
            if (switcherOpen) switcher.refresh()
        }

        private fun remember(address: String?) {
            val id = tabId ?: return
            if (privateLocked || released) return
            // Keep the live address for Undo. PersonalTabStore strips sensitive addresses before disk writes.
            rememberMetadata { tabs.remember(id, address) }
        }

        override fun onPageStart(location: String) {
            if (location == GeckoChromeSession.ERROR_DOCUMENT || failure != null) return
            navigationRevision++
            if (privateMode) cancelOwnerInteraction()
            clearFavicon()
            painted = false
            visits?.onPageStart(location)
            pendingAddress = geckoWebAddress(location)?.toASCIIString()
            security = null
            loadProgress = 0
            loadStarted = SystemClock.elapsedRealtime()
            scroll.reset()
            removeCallbacks(slowNotice)
            postDelayed(slowNotice, SLOW_LOAD_MS)
            if (attached === this) {
                setAutoHidden(false)
                updateToolbar()
            }
        }

        override fun onPageStop(success: Boolean) {
            val loaded = success && failure == null
            if (!released && !retainedForUndo) tabActivity.loaded(loaded, actionAddress != null)
            visits?.onPageStop(loaded)
            finishLoad()
            if (attached === this) updateToolbar()
            painted = loaded
            if (!loaded || released || privateLocked) return
            rememberTitle()
            loadFavicon()
            if (switcherOpen) handler.postDelayed({ capturePreview(this) }, 180L)
        }

        override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            if (privateLocked) return GeckoResult.fromValue(AllowOrDeny.DENY)
            val target = geckoWebAddress(request.uri)?.toASCIIString()
            val denial = target?.let(navigationRules::denialReason)
            if (denial != null) {
                showFailure(BrowserFailure(BrowserError.RULE, target, reason = denial), retainsPage = true)
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            val session = if (privateMode) null else (browser?.view as? GeckoView)?.session
            if (session != null && BrowserDownloadRetry.allowBlobReplay(session, request)) {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
            return features.links.decide(request)
        }

        override fun onExternalResponse(response: WebResponse): Boolean {
            if (privateLocked) return false
            val session = if (privateMode) null else (browser?.view as? GeckoView)?.session
            if (session == null || !BrowserDownloadRetry.receiveBlobReplay(session, response)) features.download(response)
            return true
        }

        override fun onFullScreen(fullScreen: Boolean) {
            if (privateLocked || switcherOpen || attached !== this || navigation.atNativeHome || failure != null) {
                if (fullScreen) browser?.exitFullScreen()
                return
            }
            if (fullScreen) {
                hideFind()
                omnibox.dismiss()
                fullscreenPage = this
            } else if (fullscreenPage === this) fullscreenPage = null
            fullscreen.show(fullScreen)
            updateChrome()
        }

        override fun onPopup(location: String, create: (BrowserPage.Events) -> BrowserPage): BrowserPage? =
            openPopup(this, location, create)

        override fun onCloseRequest() {
            if (tabId == null) dismissPopup(this)
        }
    }

    private fun rememberMetadata(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
        }
    }

    private fun canRenderThumbnails(): Boolean =
        !closed && (!privateMode || (!privateLocked && canRenderPrivateThumbnails()))

    private fun capturePreview(page: Page?) {
        val id = page?.tabId ?: return
        if (!canRenderThumbnails() || page.released || !page.painted) return
        if (page.navigation.atNativeHome || page.failure != null) return
        val gecko = page.browser?.view as? GeckoView ?: return
        if (!gecko.isShown || gecko.width == 0 || gecko.height == 0) return
        val generation = ++page.previewGeneration
        try {
            gecko.capturePixels().accept({ frame ->
                if (frame != null) {
                    if (!canRenderThumbnails() || page.released || generation != page.previewGeneration) {
                        frame.recycle()
                    } else {
                        val scale = minOf(1f, PREVIEW_WIDTH.toFloat() / frame.width, PREVIEW_HEIGHT.toFloat() / frame.height)
                        val width = (frame.width * scale).toInt().coerceAtLeast(1)
                        val height = (frame.height * scale).toInt().coerceAtLeast(1)
                        val preview = Bitmap.createScaledBitmap(frame, width, height, true)
                        if (preview !== frame) frame.recycle()
                        page.preview = preview
                        switcher.updatePreview(id, preview)
                    }
                }
            }, {})
        } catch (_: RuntimeException) {
            // A viewport can be detached before its compositor is ready.
        }
    }

    private inner class SwitcherHost : TabSwitcher.Host {
        override val privateAvailable get() = openPrivate != null
        override val sendToWebAvailable get() = !privateMode && sendToWeb != null

        override fun switchProfile() {
            if (privateLocked || closed) return
            if (privateMode) leavePrivate() else openPrivate?.invoke()
        }

        override fun open(id: String) {
            vacantPrivateId = null
            val saved = this@ManualTabView.change {
                if (tabs.snapshot.selected == id) tabs.touch(id) else tabs.select(id)
            }
            if (saved) {
                libraryTabTimes?.noteUse(id)
                closeSwitcher()
            }
        }

        override fun citedPages(groupId: String): List<String> = citedGroups[groupId]?.addresses.orEmpty()

        override fun openCitedPage(groupId: String, address: String) {
            val citations = citedGroups[groupId] ?: return
            if (closed || privateMode || !switcherOpen || address !in citations.addresses) return
            val readingTab = tabs.snapshot.tabs.firstOrNull {
                it.id == citations.readingTab && it.groupId == groupId && !it.pinned
            }
            if (readingTab != null) {
                open(readingTab.id)
                if (attached?.tabId == readingTab.id && attached?.location != address) navigate(address)
            } else if (tabs.snapshot.tabs.size == MAX_TABS) {
                showNotice(R.string.research_cited_tab_capacity)
            } else if (this@ManualTabView.change {
                citations.readingTab = addGroupTabs(groupId, listOf(address)).single()
            }) {
                closeSwitcher()
            }
        }

        override fun newTab() = openNewTab()

        override fun close(ids: List<String>, label: Int) {
            change { rememberUndo(tabs.closeTabs(ids), label) }
        }

        override fun closeGroup(id: String) {
            change { rememberUndo(tabs.closeGroup(id), R.string.switcher_group_closed) }
        }

        override fun restore(entry: ClosedTabs) = this@ManualTabView.restore(entry)

        override fun change(action: () -> Unit) {
            this@ManualTabView.change(action)
        }

        override fun bookmark(tabs: List<ManualTab>) {
            val controls = historyControls ?: return
            for (tab in tabs) {
                addressFor(tab)?.let { controls.saveBookmark(it, presentation(tab).title) }
            }
        }

        override fun share(tabs: List<ManualTab>) {
            val entries = tabs.mapNotNull(::addressFor).distinct()
            if (entries.isNotEmpty() && !privateLocked) this@ManualTabView.share(entries.joinToString("\n"))
        }

        override fun moveToPrivate(tabs: List<ManualTab>) {
            if (privateMode || !privateAvailable || movePending) return
            val entries = tabs.mapNotNull { tab -> addressFor(tab)?.let { tab.id to it } }
            if (entries.isEmpty()) {
                showNotice(R.string.switcher_move_unavailable)
                return
            }
            movePending = true
            PrivateTabsActivity.move(activity, entries.map { it.second }) { accepted ->
                movePending = false
                if (!closed) {
                    val open = this@ManualTabView.tabs.snapshot.tabs.associateBy(ManualTab::id)
                    val moved = accepted.mapNotNull { index ->
                        val (id, address) = entries.getOrNull(index) ?: return@mapNotNull null
                        id.takeIf { open[id]?.let(::addressFor) == address }
                    }
                    val saved = this@ManualTabView.change { this@ManualTabView.tabs.removeForPrivate(moved) }
                    if (saved && moved.size < tabs.size) showNotice(R.string.switcher_move_unavailable)
                }
            }
        }

        override fun sendToWeb(tabs: List<ManualTab>) {
            if (privateMode) return
            val selected = tabs.mapNotNull { tab -> addressFor(tab)?.let { SelectedTab(tab.id, it) } }
            if (selected.isNotEmpty()) sendToWeb?.invoke(selected)
        }

        override fun settings() {
            tabSettingsOpener?.invoke() ?: showNotice(R.string.switcher_settings_unavailable)
        }

        override fun presentation(tab: ManualTab): TabSwitcher.Presentation {
            val page = pages[tab.id]
            val address = addressFor(tab)
            val hostname = address?.let(::webAddress)?.host
            return TabSwitcher.Presentation(
                title = page?.let(::pageTitle)?.takeUnless { it == resources.getString(R.string.tab_loading) || it.isBlank() }
                    ?: tab.title.takeIf { it.isNotBlank() }
                    ?: hostname
                    ?: resources.getString(R.string.new_tab),
                host = hostname,
                preview = page?.preview.takeIf { canRenderThumbnails() },
                favicon = page?.icon ?: address?.let { faviconCache.get(it) },
                badge = if (privateMode) null else badgeProvider?.badgeFor(tab.id),
            )
        }

        private fun addressFor(tab: ManualTab): String? {
            val page = pages[tab.id]
            if (page != null) return page.actionAddress
            return manualTabStartAddress(tab, startPage)?.let { webAddress(it)?.toASCIIString() }
        }
    }

    companion object {
        private const val BLANK = "about:blank"
        private const val ASK_PREFIX = "@ask "
        private const val WIDE_DP = 700
        private const val SLOW_LOAD_MS = 8_000L
        private const val UNDO_MILLIS = 5_000L
        private const val PREVIEW_WIDTH = 320
        private const val PREVIEW_HEIGHT = 420

        fun personal(
            activity: Activity,
            startPage: String,
            openPrivate: (() -> Unit)? = null,
            extraControls: List<View> = emptyList(),
        ): ManualTabView = ManualTabView(
            activity, startPage, false, PersonalTabStore.personal(activity, startPage),
            openPrivate, extraControls,
        )

        internal fun privateTabs(
            activity: Activity,
            startPage: String,
            canRenderThumbnails: () -> Boolean,
            leavePrivate: () -> Unit = { activity.finish() },
            initiallyLocked: Boolean = false,
            showSwitcherInitially: Boolean = false,
            onSystemOwnerInvalidated: (ManualPageFeatures) -> Unit = {},
            onSystemOwnerReady: () -> Unit = {},
        ): ManualTabView = ManualTabView(
            activity, startPage, true, null, null, emptyList(), canRenderThumbnails, leavePrivate, initiallyLocked,
            showSwitcherInitially, onSystemOwnerInvalidated, onSystemOwnerReady,
        )
    }
}

/** UI-thread policy shared by this host's pages and their background download replays. */
private class HostNavigationPolicy(private val unavailableReason: String) : BrowserNavigationRules {
    var rules: BrowserNavigationRules? = null
    private var closedWithRules = false

    override fun denialReason(address: String): String? = if (closedWithRules) unavailableReason
        else navigationDenial(rules, address, unavailableReason)

    fun close() {
        closedWithRules = rules != null
        rules = null
    }
}
