// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.newtab.LineTask

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams as FrameParams
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import org.json.JSONObject
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ManualTabIcons
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.core.shownTitle
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.shell.profiles.OpenSource
import org.lemma.browser.shell.profiles.PendingAdmission
import org.lemma.browser.shell.profiles.PersonalProfileRecords
import org.lemma.browser.shell.profiles.PrivateContexts
import org.lemma.browser.shell.profiles.PrivateProfileRefs
import org.lemma.browser.shell.profiles.ProfileLinkActions
import org.lemma.browser.shell.profiles.ProfileLinkTarget
import org.lemma.browser.shell.profiles.ProfileOpenRequest
import org.lemma.browser.shell.profiles.ProfileResolution
import org.lemma.browser.shell.profiles.ProfileRules
import org.lemma.browser.shell.profiles.ProfileSwitchHost
import org.lemma.browser.shell.profiles.PublishHome
import org.lemma.browser.shell.profiles.SwitchAttempt
import org.lemma.browser.shell.profiles.SwitchAdmission
import org.lemma.browser.shell.profiles.SwitchSettlement
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.profiles.TabTransferOrigin
import org.lemma.browser.shell.ask.AskChatTransport
import org.lemma.browser.shell.ask.AskControls
import org.lemma.browser.shell.ask.AttachedAskPanel
import org.lemma.browser.shell.activity.ManualSiteActivity
import org.lemma.browser.shell.activity.SiteActivityGrant
import org.lemma.browser.shell.activity.SiteActivityHost
import org.lemma.browser.shell.activity.SiteActivityTracker
import org.lemma.browser.shell.activity.SiteNavigation
import org.lemma.browser.shell.activity.SiteTabSource
import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.lemma.browser.shell.ask.companionEntry
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionHandoff
import org.lemma.browser.shell.companion.CompanionAccess
import org.lemma.browser.shell.companion.CompanionGecko
import org.lemma.browser.shell.companion.CompanionTab
import org.lemma.browser.shell.companion.CaptureRequest
import org.lemma.browser.shell.companion.PrivateCompanionPanel
import org.lemma.browser.shell.companion.webUri
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.shell.chrome.BrowserError
import org.lemma.browser.shell.chrome.BrowserFailure
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.approvals.look.LineHost
import org.lemma.browser.approvals.look.Way
import org.lemma.browser.shell.omnibox.LineWays
import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.approvals.look.PageEvents
import org.lemma.browser.approvals.look.PageRef
import org.lemma.browser.shell.chrome.LinePageEvents
import org.lemma.browser.shell.chrome.LineGroupBar
import org.lemma.browser.approvals.look.LineTiles
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineRows
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.BrowserToolbar
import org.lemma.browser.shell.chrome.ChromeScroll
import org.lemma.browser.shell.chrome.GeckoChromeSession
import org.lemma.browser.shell.chrome.NavigationState
import org.lemma.browser.shell.chrome.ToolbarState
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.browserDisplayAddress
import org.lemma.browser.shell.chrome.browserErrorPage
import org.lemma.browser.shell.chrome.LineRecovery
import org.lemma.browser.shell.chrome.LookAlike
import org.lemma.browser.shell.chrome.NameEvidence
import org.lemma.browser.shell.chrome.OfflineRecovery
import org.lemma.browser.shell.chrome.ValidatedConnection
import org.lemma.browser.shell.chrome.nearbyHost
import org.lemma.browser.shell.chrome.lineErrorPage
import org.lemma.browser.shell.chrome.archiveAddress
import org.lemma.browser.shell.chrome.siteFront
import org.lemma.browser.shell.chrome.dp
import org.lemma.browser.shell.chrome.navigationDenial
import org.lemma.browser.shell.features.BrowserDownloadRetry
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserFullscreen
import org.lemma.browser.shell.features.CameraCaptureProvider
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.features.MediaPlaybackService
import org.lemma.browser.shell.features.downloadOrigin
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HistoryControls
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.HistoryVisits
import org.lemma.browser.shell.history.personalHistory
import org.lemma.browser.shell.history.historyAddress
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
import org.lemma.browser.shell.newtab.V12PrivateSearchPage
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.OmniboxHostHooks
import org.lemma.browser.shell.omnibox.OmniboxOverlay
import org.lemma.browser.shell.omnibox.OmniboxTab
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.mini.MiniBounds
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.SideAction
import org.lemma.browser.shell.mini.SidePage
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.lemma.browser.shell.omnibox.SuggestionProvider
import org.lemma.browser.shell.settings.BrowserActivityActions
import org.lemma.browser.shell.settings.BrowserDownloadSettings
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission
import org.lemma.browser.shell.settings.BrowserSettingsHost
import org.lemma.browser.shell.settings.GeckoBrowserSettings
import org.lemma.browser.shell.settings.Homepage
import org.lemma.browser.shell.settings.PdfViewer
import org.lemma.browser.shell.settings.TabSetting
import org.lemma.browser.shell.settings.ToolbarShortcut
import org.lemma.browser.shell.settings.openBrowserSettingsDialog
import org.lemma.browser.shell.siteinfo.ClaudeSiteAccessHost
import org.lemma.browser.shell.siteinfo.GeckoSiteInformation
import org.lemma.browser.shell.pagetools.PageReaderHost
import org.lemma.browser.shell.pagetools.PageTools
import org.lemma.browser.shell.pagetools.pageToolRuntime
import org.lemma.browser.shell.window.LinkedWindow
import org.lemma.browser.shell.window.OneWindow
import org.lemma.browser.shell.window.OtherTabs
import org.lemma.browser.shell.window.SharedTabKey
import org.lemma.browser.shell.window.SharedTabs
import org.lemma.browser.shell.window.ShowRequest
import org.lemma.browser.shell.window.WindowPair
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.BasicSelectionActionDelegate
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.GeckoSession.ProgressDelegate.SecurityInformation
import org.mozilla.geckoview.GeckoSession.SelectionActionDelegate
import org.mozilla.geckoview.GeckoSession.SelectionActionDelegate.Selection
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse

/** A badge for a Personal tab the host has opened in a mini browser window. */
data class TabBadge(val contentDescription: String, val icon: Drawable? = null)

fun interface TabBadgeProvider {
    fun badgeFor(tabId: String): TabBadge?
}

private fun ProfileLinkActions.register(view: ManualTabView, target: ProfileLinkTarget) =
    register(view.menuRegistry, target, view::profileLinkAvailable)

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
) : LinearLayout(activity), AutoCloseable, BrowserActivityActions, ProfileLinkTarget, LineHost {
    private val profiles = ProfileManager(activity)
    private val chromePreferences = BrowserChromePreferences(activity)
    private val lineEvents = LinePageEvents()
    private val barCovers = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    override val pages: PageEvents get() = lineEvents
    override var services: LineServices = LineServices()
        set(value) {
            field = value
            if (chromePreferences.lineLook && !closed) {
                updateToolbar()
                if (homePage.isInitialized() && homePage.value.isAttachedToWindow) homePage.value.refresh()
            }
        }
    override var assistant: Assistant? = null
        get() = field.takeUnless { privateMode }
        set(value) {
            field = value.takeUnless { privateMode }
            if (chromePreferences.lineLook && !closed) updateToolbar()
        }
    override var onAssistant: (() -> Unit)? = null
        get() = field.takeUnless { privateMode }
        set(value) { field = value.takeUnless { privateMode } }
    private val trailOpener = TrailOpener()
    override var openedBy: CharSequence?
        get() = trailOpener.pending
        set(value) {
            trailOpener.pending = value.takeIf { !privateMode && !closed && chromePreferences.lineLook }
        }

    // Host labels are valid only during the synchronous Personal link handoff.
    private fun acceptTrailSource(id: String?) {
        if (trailOpener.pending != null) {
            trailOpener.consume(id, privateMode || !chromePreferences.lineLook, System.currentTimeMillis())
        }
    }

    private fun Page.reference(): PageRef? {
        val address = displayAddress ?: return null
        val group = tabId?.let { id -> tabs.snapshot.tabs.firstOrNull { it.id == id }?.groupId }
        return PageRef(tabId ?: profile.ref, address, title, privateMode, group, session)
    }

    override val page: PageRef?
        get() = if (!chromePreferences.lineLook || closed || !isAttachedToWindow || windowVisibility != VISIBLE ||
            privateLocked || pageListCoversPage || omnibox.isShowing || pictureInPicture || heldForSwitch != null) null
        else attached?.takeUnless { it.released || it.switchingProfile }?.reference()

    override fun coverBar(owner: Any, covered: Boolean) {
        if (closed) return
        val changed = if (covered) barCovers.add(owner) else barCovers.remove(owner)
        if (changed && chromePreferences.lineLook) updateToolbar()
    }

    override fun note(words: CharSequence, button: CharSequence?, onButton: (() -> Unit)?) {
        if (chromePreferences.lineLook && !closed && !privateLocked) toolbar.note(words, button, onButton)
    }

    override fun open(address: String, private: Boolean) {
        if (closed || privateLocked || !chromePreferences.lineLook) return
        val target = webAddress(address)?.toASCIIString() ?: return
        val origin = attached?.profile?.let(TabTransferOrigin::child)
        when {
            privateMode == private -> openNewTab(target)
            private && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> PrivateTabsActivity.open(activity, target, origin = origin)
            !private -> (activity as? PrivateTabsActivity)?.openPersonal(target, origin = origin)
        }
    }

    // The launch decision belongs to this tray for its entire lifetime, including late session drains.
    // The legacy Strict context is shared and never belongs to the per-root cleanup registry.
    private val privateContexts = if (privateMode && chromePreferences.profileRoutingEnabled()) {
        PrivateContexts { profiles.clearPrivateRoot(activity, it) }
    } else null
    internal val hasPrivateRoots: Boolean get() = privateContexts != null
    private val tabProfiles = mutableMapOf<String, TabProfile>()
    private val personalProfileRecords = if (privateMode) null else PersonalProfileRecords(activity)

    private fun profileForTab(id: String): TabProfile = tabProfiles.getOrPut(id) {
        personalProfileRecords?.read(id) ?: newProfile().also { personalProfileRecords?.remember(id, it) }
    }

    private fun newProfile(opener: TabProfile? = null, incoming: TabTransferOrigin? = null): TabProfile {
        val ref = if (incoming?.switching == true) incoming.ref else
            personalProfileRecords?.allocateRef() ?: PrivateProfileRefs.process.allocateRef()
        val kind = if (privateMode) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
        return TabProfile(ref, kind, if (incoming?.switching == true) incoming.version else 1,
            if (incoming?.switching == true) incoming.openerRef else incoming?.ref ?: opener?.ref,
            if (incoming?.switching == true) incoming.openerVersion else incoming?.version ?: opener?.version,
            when {
                privateContexts != null -> opener?.context ?: privateContexts.newRoot()
                privateMode -> "private"
                else -> "personal"
            })
    }
    private val downloadOwner = WeakReference(this)
    // Private activities never construct a personal history, memory, or pinned-answer store.
    private var siteActivity: ManualSiteActivity? = null
    private val history = personalHistory(privateMode) { HistoryStore.personal(activity) }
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
    private val ask = if (privateMode) null else AskControls(activity, ::finishQuestion, ::sendQuestion,
        openChatGptComposer = ::openChatGptComposer)
    val browserPreferences = BrowserPreferences.from(activity)
    private val fullscreen = BrowserFullscreen(activity, privateMode)
    private var fullscreenPage: Page? = null
    private var pictureInPicture = false
    private val hiddenChrome = mutableMapOf<View, Int>()
    private var autoHidden = false
    private var wide = resources.configuration.screenWidthDp > WIDE_DP
    private var preferenceObserver: AutoCloseable? = null
    private var backRegistration: AutoCloseable? = null
    private var navigationDialog: Dialog? = null
    private var settingsHost = BrowserSettingsHost()
    private var claudeSiteAccessHost: ClaudeSiteAccessHost? = null
    private var browserSettingsDialog: Dialog? = null
    private var siteInformationDialog: Dialog? = null
    private val downloadSettings = if (privateMode) null else BrowserDownloadSettings(
        activity, browserPreferences,
        readerAvailable = { PdfViewer.LEMMA_READER in settingsHost.downloads?.pdfViewers.orEmpty() },
    ) { browserSettingsDialog?.window?.decorView }
    private val fullscreenControls = LinearLayout(activity).apply {
        visibility = GONE
        addView(button(R.string.browser_exit_fullscreen) { fullscreenPage?.browser?.exitFullScreen() })
        if (fullscreen.supportsPictureInPicture) {
            addView(button(R.string.browser_picture_in_picture) { fullscreen.enterPictureInPicture() })
        }
    }
    private var personalExit: PersonalExit? = null
    private var restorePanel: RestorePanel? = null
    private var restoreFailed = false
    private val menuTabs = MenuTabModel(
        restored = try {
            store?.load()
        } catch (_: IOException) {
            restoreFailed = true
            null
        },
        retainLastTab = !privateMode,
        save = { before, after ->
            store?.save(before, after)
            if (store != null) personalExit?.saved(after, store)
            libraryTabTimes?.synchronize(before, after)
        },
        now = System::currentTimeMillis,
        startPage = startPage,
    )
    private val tabs = menuTabs.tabs.apply { lineLook = { !privateMode && chromePreferences.lineLook } }
    // The existing page-list images remain local to this window. Never persist them or expose them to Personal preview.
    private val putAwayPictures = object : android.util.LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val switchMetadata = mutableMapOf<Pair<String, Boolean>, () -> Unit>()
    private var vacantPrivateId = tabs.snapshot.selected.takeIf { privateMode }
    private val preferences = TabPreferences(activity)
    private val uiHandler = Handler(Looper.getMainLooper())
    // close() cancels the tray's UI work. A session already removed from pages still needs
    // its queued disconnect acknowledgement or the original timeout to close that session.
    private val drainHandler = Handler(Looper.getMainLooper())
    private val style = TabSwitcherStyle(activity, privateMode)
    private var privateLocked = privateMode && initiallyLocked
    private var switcherOpen = showSwitcherInitially
    private var badgeProvider: TabBadgeProvider? = null
    private var miniTabs: MiniTabWindow? = null
    private var sideWindow: MiniBrowserView? = null
    private var sideId: String? = null
    private var sideButton = false
    private var sideFocus: SidePage? = null
    private val pageOrigin = IntArray(2)
    private val miniOrigin = IntArray(2)
    private var sendToWeb: ((List<SelectedTab>) -> Unit)? = null
    private var tabSettingsOpener: (() -> Unit)? = null
    private var movePending = false
    private val undoWindow = TabUndoWindow<PendingClose>(SystemClock::elapsedRealtime)
    private val undo: PendingClose? get() = undoWindow.retained
    private val expireUndo = Runnable { clearUndo() }
    private val faviconCache = TabFaviconCache()
    private var iconExtension: WebExtension? = null
    private var iconInstallStarted = false
    private val activePages = mutableMapOf<String, Page>()
    private var heldForSwitch: Page? = null
    private var heldSwitchId: String? = null
    private class CitedPages(val addresses: List<String>, var readingTab: String? = null)
    private val citedGroups = mutableMapOf<String, CitedPages>()
    private val popups = mutableListOf<Page>()
    private val viewport = GeckoPageFrame(activity)
    private var privateSearchShowing = false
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
    private val popupOrigin = TextView(activity).apply {
        visibility = GONE
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        isFocusable = true
    }
    private val notices = TextView(activity).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val browserChrome = LinearLayout(activity).apply {
        orientation = VERTICAL
        if (privateLocked) visibility = INVISIBLE
    }
    private val panes = FrameLayout(activity)
    private val tabletScrim = View(activity).apply {
        visibility = GONE
        setBackgroundColor(org.lemma.browser.approvals.look.LineFill.scrim.of(activity))
        alpha = .42f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { closeSwitcher() }
    }
    private val tabletPages = FrameLayout(activity).apply { visibility = GONE }
    private var dockedPages = false
    private val pageListCoversPage get() = switcherOpen && !dockedPages
    private var companionInset = 0
    private val switcher = TabSwitcher(activity, privateMode, preferences, tabs, SwitcherHost()).apply { onBack = { closeSwitcher() } }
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
    /**
     * B43: where the rail's destinations go (today, study, calendar, life, progress). The host that can open a workspace
     * route sets it; without one the rail leaves the browser for the workspace, as Back to workspace does.
     */
    var workspaceDestination: ((String) -> Unit)? = null

    /** B44 (#89): the rail's + (Capture) button. The host that has a capture flow sets it; unset, the button does nothing. */
    var captureRequested: (() -> Unit)? = null

    private val sidebar = V12TabletSidebar(
        activity,
        destination = { route -> workspaceDestination?.invoke(route) ?: leaveBrowser() },
        privateMode = privateMode,
        privateAvailable = openPrivate != null,
        switchSpace = { if (!privateLocked && !closed) switchWindow(list = false) },
        capture = { captureRequested?.invoke() },
        perform = { id ->
            val context = attached?.menuContext(MenuTarget.PAGE)
            if (context != null) menuRegistry.perform(id, context) else if (id == MenuIds.BackToWorkspace) leaveBrowser()
        },
    ).apply { visibility = GONE }
    private val findSlot = FrameLayout(activity)
    private var findBar: FindBar? = null
    private var attached: Page? = null
    private var boundProfileSwitch: Page? = null
    private var boundProfileFlag: Boolean? = null
    private var lastForegroundTabId: String? = null
    private var closed = false
    /** B60: this tray's window and the Private one share a task. The Private window owns its own half. */
    private val windowPair: WindowPair? = if (privateMode) (activity as? PrivateTabsActivity)?.windowPair
    else if (OneWindow.possible(activity, activity.componentName)) WindowPair(activity, privateMode = false, own = object : LinkedWindow {
        override fun show(request: ShowRequest) { showShared(request) }
        override fun close(tab: SharedTabKey) = closeShared(tab)
        override fun sharedTabs(titles: Boolean) = sharedTabs(locked = false, titles)
    }) else null
    private val otherTabs = object : OtherTabs.Viewer {
        override fun otherTabsChanged() {
            if (closed || privateLocked) return
            if (switcherOpen) switcher.refresh()
            updateToolbar()
        }

        override fun showOtherTitles(titles: Map<SharedTabKey, String>) = switcher.showOtherTitles(titles)
    }
    private var privateCompanionVisible = false
    private val privateCompanionBinding = PrivateCompanionBinding<PrivateCompanionBridge>()
    private var privateCompanionPanel: PrivateCompanionPanel? = null
    private var privateCapture: CompanionGecko? = null
    private var privateStoppedTab: PrivateCompanionTab? = null
    private var privateOpenOnReady = false
    private val privateAccess by lazy { CompanionAccess(RuleEngine(RuleDefaults.bundled())::requestable) }
    private val privateRefresh = object : Runnable {
        override fun run() {
            val panel = privateCompanionPanel ?: return
            val tab = currentPrivateCompanionTab()
            val bridge = privateCompanionBinding.current
            val feed = tab?.let { bridge?.view(it, chromePreferences.lineLook) }
            if (feed == null) {
                retirePrivateCompanion()
                toolbar.setPrivateCompanionAvailable(false)
                return
            }
            panel.render(feed.events, feed.state)
            panel.setReadAvailable(privateCapture?.isReady == true)
            uiHandler.postDelayed(this, 400)
        }
    }
    private val pageTools = PageTools(
        activity, privateMode, MediaPlaybackService.narrationNotification(activity, privateMode),
        savePdf = { attached?.let { downloadPage(PageStamp(it)) } },
        shareLink = ::share, copyLink = ::copyText, notice = ::showNotice,
        sendToReader = { PageReaderHost.sendToReader(this) },
    )

    /** Register owner-supplied menu capabilities on the main thread. */
    val menuHost = MenuHost()
    val menuRegistry = MenuRegistry(menuHost)
    private var menuSheet: BrowserMenuSheet? = null
    private var selectionToolbar: HorizontalScrollView? = null
    private var activeSelection: Selection? = null
    internal fun selectedWordsBounds() = activeSelection?.screenRect?.let { android.graphics.RectF(it) }
    private var bookmarkEdit: AlertDialog? = null
    private var bookmarkSnackbar: View? = null
    private val privateMenuImages = mutableSetOf<File>()
    private var mediaControls: MenuMediaControls? = null
    private var audioPicture: Pair<Page, View>? = null

    private val privateLock = NewTabPrivateLock(
        enabled = { preferences.lockPrivateTabs },
        setEnabled = { preferences.setLockPrivateTabs(it) },
        unavailableReason = { preferences.lockPrivateTabsUnavailableReason },
    )
    private var newTabHooks = if (privateMode) NewTabHooks(privateTabLock = privateLock) else NewTabHooks()
    private val navigationRules = HostNavigationPolicy(resources.getString(R.string.browser_rule_unavailable))
    private fun isFirstPage(): Boolean = !privateMode && attached?.tabId == tabs.snapshot.tabs.firstOrNull()?.id

    private val homePage = lazy {
        NewTabPage(activity, privateMode, history, ::openOmnibox, ::openHomeLink,
            onPrivateTabs = if (privateMode) ::openTabSwitcher else null,
            onPersonalTabs = if (privateMode) ({ if (!privateLocked && !closed) leavePrivate() }) else null,
            onPrivateSearch = ::openPrivateSearch,
            lineActions = org.lemma.browser.shell.newtab.LineHomeActions(
                first = ::isFirstPage,
                count = { countedPages() },
                pages = ::openTabSwitcher,
                reading = { openLibrary(LibraryPage.READING_LIST) },
                history = { openLibrary(LibraryPage.HISTORY) },
                profile = {
                    if (chromePreferences.profileRoutingEnabled()) attached?.switchProfile()
                    else if (privateMode) leavePrivate()
                    else if (openPrivate != null) PrivateTabsActivity.openNewTab(activity)
                },
                canSwitch = { privateMode || (openPrivate != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) },
            ),
        ).apply {
            setHooks(newTabHooks)
        }
    }
    private val toolbar = BrowserToolbar(
        activity, privateMode,
        BrowserToolbar.Actions(
            edit = { focusedAction(SideAction.EDIT, ::openOmnibox) },
            siteInfo = { focusedAction(SideAction.MENU, ::showSiteInformation) },
            reloadStop = { focusedAction(SideAction.RELOAD, ::reloadOrStop) },
            back = { focusedAction(SideAction.BACK) { if (!backInTab()) exhaustedBack() } },
            forward = { focusedAction(SideAction.FORWARD) { attached?.move(back = false) } },
            history = { back -> sideFocus == null && showNavigationHistory(back) },
            split = ::toggleTwoPages,
            newTab = { openNewTab() },
            share = { focusedAction(SideAction.SHARE) {
            if (chromePreferences.lineLook) addressButton(MenuIds.SharePage, run = true)
            else attached?.actionAddress?.let(::share)
        } },
            bookmark = {
                val focused = sideFocus
                if (focused == null) bookmarkPage()
                else focused.page.address.takeIf { webAddress(it) != null }?.let {
                    historyControls?.saveBookmark(it, focused.page.title)
                }
            },
            readAloud = { addressButton(MenuIds.PageListen, run = true) },
            canReadAloud = { addressButton(MenuIds.PageListen, run = false) },
            drawToAsk = { addressButton(MenuIds.DrawToAsk, run = true) },
            canDrawToAsk = { addressButton(MenuIds.DrawToAsk, run = false) },
            ask = {
                if (privateMode && privateCompanionAvailable()) showPrivateCompanion()
                else if (!chromePreferences.v12Look) {
                    if (privateMode) openNewTab() else showOmnibox(forAsk = true)
                }
            },
            tabs = ::toggleTrayOrClosePopup,
            menu = { focusedAction(SideAction.MENU, ::openMenu) },
            swipeTab = ::swipeTab,
            openTray = { openTabSwitcher() },
            close = ::leaveBrowser,
            destination = { route ->
                if (route != "web" && !privateMode && !closed) workspaceDestination?.invoke(route) ?: leaveBrowser()
            },
            newPrivate = if (!privateMode && openPrivate != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ({ PrivateTabsActivity.openNewTab(activity) }) else null,
        ),
    )
    private val omnibox = OmniboxOverlay(
        activity, privateMode, chromePreferences, history, ::omniboxTabs, ::navigate, ::selectSuggestedTab, ::share,
        onDismiss = ::afterOmniboxDismissed,
        askActions = ask?.actions,
        onQueryChanged = { query -> ask?.update(addressBarInput(query)) },
        reloadPage = ::reloadOrStop,
        openBrowserList = { target ->
            when (target) {
                "web:tabs", "web:open-pages", "web:pages" -> openTabSwitcher()
                "web:reading" -> openLibrary(LibraryPage.READING_LIST)
                "web:history" -> openLibrary(LibraryPage.HISTORY)
                "web:stars" -> openLibrary(LibraryPage.BOOKMARKS)
                "web:downloads" -> openLibrary(LibraryPage.DOWNLOADS)
            }
        },
    )

    data class SelectedTab(val id: String, val address: String)

    /** Bind only after local owner consent. Close the returned handle to discard tracking state. */
    fun bindSiteActivity(grant: SiteActivityGrant, host: SiteActivityHost): AutoCloseable? {
        if (privateMode || closed || enclosingDriveChrome() != null) return null
        siteActivity?.revoke()
        siteActivity = null
        val tracker = SiteActivityTracker.attach(SiteTabSource.MANUAL_PERSONAL, grant, host,
            SystemClock::elapsedRealtime) ?: return null
        val binding = ManualSiteActivity(this, tracker) {
            if (tabs.switchPending || heldForSwitch != null || enclosingDriveChrome() != null) null
            else attached?.attendedTab()
        }
        siteActivity = binding
        binding.sample()
        return AutoCloseable {
            binding.revoke()
            if (siteActivity === binding) siteActivity = null
        }
    }

    /** Incoming handoffs are Personal only; they do not require a currently loaded page. */
    fun canReceivePersonalTab(): Boolean = !closed && !privateMode && !privateLocked

    internal var readingWindow: GroupReadingWindow? = null

    internal fun readingForeground(source: ReadingSource) =
        tabs.snapshot.selected == source.selected && popups.isEmpty() && !privateLocked && !pictureInPicture &&
            !tabs.switchPending && heldForSwitch == null && fullscreenPage == null

    /** A watched routine retains this window's own Personal tray while its Drive seat is attached. */
    internal fun groupSource(id: String, watched: Boolean): ReadingSource? {
        if (Looper.myLooper() != Looper.getMainLooper() || !chromePreferences.lineLook || !canReceivePersonalTab() ||
            !preferences.tabGroupsEnabled || activity.isFinishing || activity.isDestroyed || pictureInPicture ||
            tabs.switchPending || heldForSwitch != null || restoreFailed) return null
        if (watched) {
            if (isAttachedToWindow) return null
        } else if (!isAttachedToWindow || !isShown || windowVisibility != VISIBLE) return null
        val snapshot = tabs.snapshot
        if (snapshot.switchRecovery != null) return null
        val placement = snapshot.readingPlacement(id) ?: return null
        val entries = placement.members.map { tab ->
            val page = activePages[tab.id]
            if (placement.away.any { it.value.id == tab.id }) {
                // These durable rows belong only to the Personal store. They have no live profile.
                if (page != null || tab.id in tabProfiles) return null
            } else if (tabProfiles[tab.id]?.kind != TabProfileKind.PERSONAL) return null
            if (page?.switchingProfile == true || page?.session?.settings?.usePrivateMode == true) return null
            val address = tab.address ?: return null
            if (page?.actionAddress?.let { it != address } == true || store?.addressFor(address) == null) return null
            ReadingTarget(tab.id, address, tab.title.ifBlank { tab.host ?: resources.getString(R.string.new_tab) },
                true, page?.documentRevision)
        }
        if (entries.isEmpty()) return null
        val room = store?.persistence as? PersonalRoomTabStore ?: return null
        val layer = if (watched) activity.findViewById<FrameLayout>(android.R.id.content) ?: return null else panes
        return ReadingSource(activity, layer, room.database(), placement, entries)
    }

    internal fun finishReading(source: ReadingSource, ask: ReadQuestion, rows: List<PageFinding>): Boolean {
        if (!canReceivePersonalTab() || !readingForeground(source) || !source.visible()) return false
        val returned = source.placement.afterwards(tabs, ask, rows) ?: return false
        if (returned.isNotEmpty()) {
            // Publish identities and counts only. syncViews() can reactivate or retry the selected page.
            returned.forEach { profileForTab(it) }
            if (isAttachedToWindow) {
                if (switcherOpen) switcher.refresh()
                updateToolbar()
            }
        }
        return true
    }

    internal fun allowsGroupRead(address: String): Boolean =
        !closed && !privateMode && chromePreferences.lineLook && webAddress(address) != null &&
            navigationRules.denialReason(address) == null

    internal fun selectReadingPage(group: String, page: ReadingTarget) {
        val source = groupSource(group, false)?.takeIf { it.visible() && page in it.pages } ?: return
        if (source.placement.away.any { it.value.id == page.handle }) {
            var restored = false
            if (!change { restored = tabs.bringBack(setOf(page.handle)) } || !restored) return
        }
        if (selectFullTab(page.handle)) closeSwitcher()
    }

    internal fun ownerReadingGroups(): List<ReadingGroup> {
        if (Looper.myLooper() != Looper.getMainLooper() || !chromePreferences.lineLook || !canReceivePersonalTab() ||
            !isAttachedToWindow || !isShown || windowVisibility != VISIBLE || !activity.hasWindowFocus() ||
            activity.isFinishing || activity.isDestroyed || tabs.switchPending || heldForSwitch != null ||
            activity.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked != false) return emptyList()
        return tabs.snapshot.readingLabels(privateMode, { id ->
            tabProfiles[id]?.kind == TabProfileKind.PERSONAL &&
                activePages[id]?.let { !it.switchingProfile && it.session?.settings?.usePrivateMode != true } != false
        }, resources.getString(R.string.new_tab))
    }

    /** Read the current selection on a user-initiated handoff. Pop-ups and private pages stay local. */
    fun selectedPersonalTab(): SelectedTab? {
        if (privateMode || pageListCoversPage) return null
        val page = attached ?: return null
        return SelectedTab(page.tabId ?: return null, page.actionAddress ?: return null)
    }

    /** The embedding app must confirm both its own lock state and permission to display a local picture. */
    var canShowPersonalPreview: (() -> Boolean)? = null

    /** UI thread, existing page-list picture only. The caller owns the copy and discards it on dismissal. */
    fun personalPreview(id: String): Bitmap? {
        if (Looper.myLooper() != Looper.getMainLooper() || privateMode || !chromePreferences.lineLook) return null
        val allowed = try { canShowPersonalPreview?.invoke() == true } catch (_: RuntimeException) { false }
        if (!allowed) return null
        val page = attached ?: return null
        val view = page.browser?.view ?: return null
        val secure = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        val locked = activity.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked != false
        return PersonalPreview(
            line = chromePreferences.lineLook,
            personal = !privateMode && page.profile.kind == TabProfileKind.PERSONAL && !page.switchingProfile,
            active = page.tabId == id && tabs.snapshot.selected == id && activePages[id] === page &&
                !page.released && page.painted && !page.isLoading && page.failure == null &&
                !page.navigation.atNativeHome && !tabs.switchPending && heldForSwitch == null,
            visible = isAttachedToWindow && isShown && windowVisibility == VISIBLE && view.isShown &&
                activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed &&
                !pageListCoversPage && !omnibox.isShowing && popups.isEmpty() && !pictureInPicture && barCovers.isEmpty(),
            capturable = canRenderThumbnails() && !secure,
            unlocked = !locked && !privateLocked && allowed,
        ).copy({ page.preview?.takeUnless { it.isRecycled } }) { image ->
            try { image.copy(Bitmap.Config.ARGB_8888, false) } catch (_: RuntimeException) { null }
        }
    }

    /** A paused video can have metadata before Gecko creates an active MediaSession. */
    internal var pausedVideoSeek: ((GeckoSession, String, Double, Boolean) -> Boolean)? = null

    /** Real, currently seekable media in this exact Personal page, including a live background tab. */
    fun canSeekPersonalTab(id: String, address: String, seconds: Double): Boolean =
        !closed && !privateMode && chromePreferences.v12Look && tabs.snapshot.tabs.any { it.id == id } &&
            activePages[id]?.takeIf { it.actionAddress == address }?.canSeekAbsolute(seconds) == true

    /** Must be called after selecting the tab; never seek the previous foreground page. */
    fun seekPersonalTab(id: String, address: String, seconds: Double): Boolean {
        if (selectedPersonalTab() != SelectedTab(id, address) || !canSeekPersonalTab(id, address, seconds)) return false
        return attached?.seekAbsolute(seconds) == true
    }

    fun canReopenPersonalTab(id: String, address: String, group: String): Boolean =
        !closed && !privateMode && !privateLocked && chromePreferences.v12Look && canOpenTab() &&
            (group == "ungrouped" || preferences.tabGroupsEnabled) &&
            tabs.canReopenAddress(id, address, group.takeUnless { it == "ungrouped" })

    fun reopenPersonalTab(id: String, address: String, group: String): Boolean {
        if (!canReopenPersonalTab(id, address, group)) return false
        var reopened = false
        val saved = change { reopened = tabs.reopenAddress(id, address, group.takeUnless { it == "ungrouped" }) }
        if (saved && reopened) closeSwitcher()
        return saved && reopened
    }

    internal fun selectedPersonalSession(tab: SelectedTab): GeckoSession? =
        attached?.session?.takeIf { selectedPersonalTab() == tab && it.isOpen && !it.settings.usePrivateMode }

    /** Borrow a single page-owned upload for the local pen review only. */
    internal fun penDocument(session: GeckoSession): File? = attached?.takeIf {
        !closed && !privateMode && !it.released && it.session === session && session.isOpen &&
            !session.settings.usePrivateMode && it.hasWebDocument && it.tabId == tabs.snapshot.selected
    }?.features?.prompts?.singleGivenPdf()

    /** Stage a new shared-text/photo Hand-off on the UI thread. Only the owner's Send transmits it. */
    fun openCompanionHandoff(text: String, jpeg: ByteArray): Boolean = CompanionHandoff.open(
        (parent as? CompanionBrowser)?.takeIf { it.browser === this && !closed }?.handoff,
        privateMode, text, jpeg,
    )

    /** Lends a rendered Personal tab to the mini host. The full shell retains ownership. */
    fun personalTabForMini(id: String): MiniPersonalTab<GeckoSession>? {
        if (closed || privateMode || tabs.snapshot.tabs.none { it.id == id }) return null
        val view = activePages[id]?.takeIf { it.actionAddress != null }?.browser?.view as? GeckoView ?: return null
        return view.session?.let { geckoPersonalTab(id, view) }
    }

    /** The phone supplies the transport for an already-attached owner-visible chat on the UI thread. */
    fun setAttachedAskChat(chat: AskChatTransport?) = setAttachedAskChat(chat, "Claude")

    /** Provider is host-supplied, never inferred from the answer's text. */
    fun setAttachedAskChat(chat: AskChatTransport?, provider: String) {
        if (privateMode || closed) return
        answers?.attach(chat, provider)
        ask?.setAttached(chat != null)
    }

    internal fun canOfferChatGpt(question: String): Boolean =
        !privateMode && !closed && chromePreferences.v12Look && ask?.chatGptQuestion(question) != null

    /** Keep the explicit provider hand-off bound to the Personal page that opened the composer. */
    fun openChatGptComposer(question: String): Boolean {
        val controls = ask ?: return false
        if (!canOfferChatGpt(question) || !controls.canOpenChatGptDraft()) return false
        val page = selectedPersonalTab() ?: return false
        val session = selectedPersonalSession(page) ?: return false
        return answers?.openChatGptComposer(question.trim()) { draft ->
            if (!closed && chromePreferences.v12Look && selectedPersonalSession(page) === session) {
                controls.launchChatGptDraft(draft)
            }
        } == true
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
    fun openLibrary(page: LibraryPage) = openLibrary(page, savedFirst = false)

    private fun openLibrary(page: LibraryPage, savedFirst: Boolean) {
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
            navigation = org.lemma.browser.shell.library.LibraryNavigation(
                ::openOmnibox,
                { route -> if (route != "web" && !closed) workspaceDestination?.invoke(route) ?: leaveBrowser() },
                { onAssistant },
                { findViewById<View>(R.id.browser_ask)?.companionEntry?.choose },
            ),
            // B47H: History's empty state opens a real new tab (never a blank address through validation).
            openNewTab = {
                if (switcherOpen) closeSwitcher()
                openNewTab()
            },
        ).also { library = it }
        current.show(page, fromHistory = false, savedFirst = savedFirst)
    }

    /** The host menu can add the current personal page to the same Reading list. */
    fun addCurrentPageToReadingList() {
        val (address, title) = currentLibraryPage() ?: return
        addToReadingList(address, title)
    }

    private fun addToReadingList(address: String, title: String) {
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

    /** Registers only the Settings destinations the embedding host implements. */
    fun setBrowserSettingsHost(host: BrowserSettingsHost) {
        if (!closed) settingsHost = host
    }

    /** A20 owns verified grants, revocation and phone approval for Personal sites. */
    fun setClaudeSiteAccessHost(host: ClaudeSiteAccessHost?) {
        if (!closed && !privateMode) claudeSiteAccessHost = host
    }

    /** Entry point for the browser menu and the host's Settings route. */
    fun showBrowserSettings() {
        if (closed || privateLocked || pictureInPicture || browserSettingsDialog?.isShowing == true) return
        omnibox.dismiss()
        dismissMenuSurfaces()
        navigationDialog?.dismiss()
        siteInformationDialog?.dismiss()
        // The native new-tab page has no session, but an autoplay edit can reload a background tab.
        val siteSettings = if (privateMode) null else {
            attached?.siteInformation ?: activePages.values.firstNotNullOfOrNull { it.siteInformation }
        }
        val host = pageTools.registerSettings(settingsHost).copy(
            toolbarShortcuts = buildSet {
                addAll(listOf(ToolbarShortcut.NEW_TAB, ToolbarShortcut.SHARE, ToolbarShortcut.BOOKMARK))
                if (!privateMode && findViewById<View>(R.id.browser_ask)?.companionEntry != null) {
                    add(ToolbarShortcut.DRAW_TO_ASK)
                }
            },
            newTabShortcutsAvailable = !privateMode,
            tabSettings = TabSetting.entries.toSet(),
            privateMode = privateMode,
            siteSettings = siteSettings,
            backgroundPlayAvailable = !privateMode,
            pictureInPictureAvailable = fullscreen.supportsPictureInPicture,
            downloads = settingsHost.downloads ?: downloadSettings?.controls,
        )
        lateinit var dialog: Dialog
        dialog = openBrowserSettingsDialog(activity, browserPreferences, host,
            getSession = { (attached?.browser?.view as? GeckoView)?.session }) {
            if (browserSettingsDialog === dialog) {
                browserSettingsDialog = null
                if (!closed && !privateLocked && switcherOpen) switcher.refresh()
            }
        }
        browserSettingsDialog = dialog
    }

    /** External VIEW intents are standalone, never an implicit Personal override. */
    override fun openExternalAddress(location: String) {
        if (closed || privateMode) return
        val target = webAddress(location)?.toASCIIString() ?: return
        if (chromePreferences.profileRoutingEnabled()) {
            PrivateTabsActivity.open(activity, target)
        } else {
            // Android 8/9 have no isolated Strict runtime; keep B47's Personal VIEW behaviour.
            openPersonalAddress(target, origin = null, ownerOpened = false)
        }
    }

    /** Native owner hand-off only; the receiving activity must authenticate its capability first. */
    fun openPersonalAddress(location: String, origin: TabTransferOrigin? = null): Boolean =
        openPersonalAddress(location, origin, ownerOpened = true)

    private fun openPersonalAddress(location: String, origin: TabTransferOrigin?, ownerOpened: Boolean): Boolean {
        if (closed || privateMode || tabs.switchPending || origin?.switching == true ||
            (location == BLANK && popups.isNotEmpty())) return false
        val target = if (location == BLANK) NATIVE_NEW_TAB_ADDRESS else webAddress(location)?.toASCIIString() ?: return false
        if (tabs.snapshot.tabs.size >= MAX_TABS) {
            showNotice(R.string.popup_capacity)
            return false
        }
        browserSettingsDialog?.dismiss()
        siteInformationDialog?.dismiss()
        navigationDialog?.dismiss()
        dismissMenuSurfaces()
        omnibox.dismiss()
        val behindPopup = !retirePopups()
        val before = tabs.snapshot.selected
        val accepted = change {
            tabs.openAddresses(listOf(target))
            val tab = tabs.snapshot.tabs.firstOrNull { it.id == tabs.snapshot.selected && it.id != before }
            if (tab != null && origin != null) {
                activePages[tab.id] = Page(tab.id, tabStartAddress(tab), profile = newProfile(incoming = origin))
            }
            if (tab != null && ownerOpened && siteActivity != null && target != NATIVE_NEW_TAB_ADDRESS) {
                activePages.getOrPut(tab.id) { Page(tab.id, tabStartAddress(tab), tab.title) }.ownerOpenIdentity = siteActivity?.identity
            }
        }
        if (accepted) {
            if (!ownerOpened && origin == null) acceptTrailSource(tabs.snapshot.selected?.takeUnless { it == before })
            closeSwitcher()
            if (behindPopup) showNotice(R.string.popup_kept)
        }
        return accepted
    }

    /** Presents an already-denied native navigation together with its technical rule reason. */
    fun showRuleBlockedPage(address: String, reason: String = resources.getString(R.string.browser_rule_detail)) {
        val page = attached?.takeUnless { closed || privateLocked || pageListCoversPage } ?: return
        val target = webAddress(address)?.toASCIIString() ?: return
        page.showFailure(BrowserFailure(BrowserError.RULE, target, reason = reason), retainsPage = true)
    }

    fun openOmnibox() = showOmnibox(forAsk = false)

    private fun openPrivateSearch() {
        if (!privateMode || !chromePreferences.v12Look || closed || privateLocked || pageListCoversPage ||
            attached?.navigation?.atNativeHome != true) {
            openOmnibox()
            return
        }
        privateSearchShowing = true
        attached?.let(::renderPage)
    }

    private fun closePrivateSearch() {
        if (!privateSearchShowing) return
        privateSearchShowing = false
        attached?.let(::renderPage)
    }

    private fun submitPrivateSearch(terms: String) {
        if (!privateSearchShowing || !privateMode || !chromePreferences.v12Look) return
        chromePreferences.searchAddress(terms.trim())?.let(::navigate)
    }

    override fun onUserLeaveHint() {
        siteActivity?.sample(false)
        if (!closed && !privateLocked && fullscreen.supportsPictureInPicture && fullscreenPage != null &&
            browserSettingsDialog?.isShowing != true && siteInformationDialog?.isShowing != true &&
            browserPreferences[BrowserPreferences.PictureInPictureOnLeave]
        ) {
            fullscreen.enterPictureInPicture()
        }
    }

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        pictureInPicture = enabled
        siteActivity?.sample()
        if (enabled) {
            attached?.cancelSiteInteraction()
            dismissMenuSurfaces()
            hideMediaControls()
        } else {
            audioPicture?.let { (page, view) ->
                viewport.removeView(view)
                audioPicture = null
                page.browser?.exitFullScreen()
            }
        }
        updateChrome()
    }

    init {
        windowPair?.others?.viewer = otherTabs
        menuHost.backToWorkspace = { leaveBrowser() }
        registerMenuActions()
        viewport.gestures = ::pageGestures
        answers?.statusChanged = omnibox::showAskStatus
        answers?.askFromPins = {
            if (chromePreferences.v12Look) {
                if (!closed && !privateMode) findViewById<View>(R.id.browser_ask)?.companionEntry?.open?.invoke("")
            } else showOmnibox(forAsk = true)
        }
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
        panes.apply {
            addView(browserChrome, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(tabletScrim, FrameParams(MATCH_PARENT, MATCH_PARENT))
            addView(switcher, FrameParams(MATCH_PARENT, MATCH_PARENT))
            addView(omnibox.view, FrameParams(MATCH_PARENT, MATCH_PARENT))
        }
        addView(LinearLayout(activity).apply {
            orientation = HORIZONTAL
            addView(sidebar, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            addView(tabletPages, LayoutParams(dp(312), MATCH_PARENT))
            addView(panes, LayoutParams(0, MATCH_PARENT, 1f))
        }, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(notices, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(undoBar, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = style.dp(12)
            marginEnd = style.dp(12)
            topMargin = style.dp(4)
            bottomMargin = style.dp(8)
        })
        browserChrome.apply {
            addView(toolbar.top, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(pageTools.translateBar, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(popupOrigin, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(viewportArea, LayoutParams(MATCH_PARENT, 0, 1f))
            addView(fullscreenControls)
            extraControls.forEach(::addView)
            addView(findSlot)
            answers?.view?.let(::addView)
            addView(toolbar.bottom, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val pill = toolbar.address.parent as LinearLayout
        pill.addView(pageTools.readerIcon, pill.indexOfChild(toolbar.address) + 1, LayoutParams(dp(48), dp(48)))
        offerAfterCrash()
        updatePlacement()
        val followingSwitch = store?.followSwitch(tabs) { saved ->
            flushSwitchMetadata()
            syncViews()
            if (!saved) showNotice(R.string.tab_save_failed)
        } == true
        if (followingSwitch) syncViews() else change { tabs.initialize() }
        if (restoreFailed) showNotice(R.string.tab_restore_failed)
    }

    private fun offerAfterCrash() {
        if (privateMode || !chromePreferences.lineLook || store == null || restoreFailed ||
            tabs.switchPending || history == null || personalExit != null) return
        personalExit = PersonalExit.start(activity, tabs.snapshot)
        val recovery = personalExit?.take() ?: return
        fun current() = !closed && !privateLocked && !tabs.switchPending && heldForSwitch == null &&
            chromePreferences.lineLook && restorePanel?.recovery === recovery && recovery.current(tabs.snapshot)
        restorePanel = RestorePanel(activity, recovery, history,
            onward = {
                if (current()) {
                    removeRestorePanel()
                    syncViews()
                }
            },
            clean = { if (current()) change { recovery.clean(tabs) } },
            find = { if (current()) openLibrary(LibraryPage.HISTORY) },
        ).also { viewportArea.addView(it, FrameParams(MATCH_PARENT, MATCH_PARENT)) }
    }

    private fun syncRestoreLook() {
        if (privateMode) return
        if (chromePreferences.lineLook) {
            if (personalExit == null) offerAfterCrash()
        } else if (personalExit != null || tabs.snapshot.parked.isNotEmpty() || tabs.snapshot.parkedGroups.isNotEmpty()) {
            stopRestoreTracking()
            syncViews()
        }
    }

    private fun removeRestorePanel() {
        restorePanel?.let { viewportArea.removeView(it) }
        restorePanel = null
    }

    private fun stopRestoreTracking() {
        personalExit?.close()
        personalExit = null
        removeRestorePanel()
    }

    private var currentTask: LineTask? = null
    private var taskListener: AutoCloseable? = null
    private val lineTaskSource get() =
        if (privateMode || !chromePreferences.lineLook || closed || !isAttachedToWindow) null
        else (parent as? CompanionBrowser)?.takeIf { it.browser === this }?.lineTasks

    private fun bindLineTask() {
        taskListener?.close()
        taskListener = null
        currentTask = null
        val source = lineTaskSource ?: return
        taskListener = source.listen { task ->
            if (source === lineTaskSource && currentTask != task) {
                currentTask = task
                updateToolbar()
                if (switcherOpen) switcher.refresh()
            }
        }
    }

    private fun countedPages() = tabs.snapshot.tabs.size + (windowPair?.others?.tabs?.size ?: 0) +
        (currentTask?.pages?.takeIf { lineTaskSource != null } ?: 0)

    private var connection: ValidatedConnection? = null

    private fun monitorConnection() {
        if (!chromePreferences.lineLook || closed || !isAttachedToWindow) {
            connection?.close()
            connection = null
        } else if (connection == null) {
            connection = ValidatedConnection(activity, uiHandler) { online ->
                if (online == false) (activePages.values + popups).forEach {
                    it.offlineWait.consume(it.failure, false, false)
                }
                if (online == true) retryVisibleOffline()
            }
        }
    }

    private fun retryVisibleOffline() {
        val page = attached ?: return
        if (page.failure?.type != BrowserError.OFFLINE || !chromePreferences.lineLook ||
            !isShown || windowVisibility != VISIBLE || !activity.hasWindowFocus() ||
            tabs.switchPending || !PageStamp(page).isCurrent()) return
        page.offlineWait.consume(page.failure, connection?.validated(), true)?.let(::navigate)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        siteActivity?.sample()
        if (closed) return
        // A tray may have been detached from its preference observer while the owner changed looks.
        syncRestoreLook()
        if (chromePreferences.lineLook && !privateMode) post { bindLineTask() }
        updatePlacement()
        monitorConnection()
        preferenceObserver = chromePreferences.observeChromeChanges {
            monitorConnection()
            if (!chromePreferences.lineLook) trailOpener.clear()
            syncRestoreLook()
            updatePlacement()
            if (!privateMode) bindLineTask()
        }
        if (!privateMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backRegistration = registerBack()
        }
    }

    override fun onDetachedFromWindow() {
        connection?.close()
        connection = null
        taskListener?.close()
        taskListener = null
        currentTask = null
        siteActivity?.sample(false)
        lineEvents.display(null)
        if (privateMode) retirePrivateCompanion()
        attached?.invalidateMenuActions()
        attached?.dismissEditorSelection()
        backRegistration?.close()
        backRegistration = null
        omnibox.dismiss()
        browserSettingsDialog?.dismiss()
        attached?.cancelSiteInteraction()
        preferenceObserver?.close()
        preferenceObserver = null
        pageTools.setChromeVisible(false)
        pageTools.select(null)
        super.onDetachedFromWindow()
        lineEvents.display(null)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        siteActivity?.sample(hasWindowFocus)
        if (hasWindowFocus && !closed) {
            pageTools.onHostFocus()
            resumeAttachedPage()
            attached?.inspectMissingPage()
            retryVisibleOffline()
        }
    }

    /** B45: coming back to the browser re-activates its page and refreshes the tab thumbnails that were taken black. */
    private fun resumeAttachedPage() {
        val page = attached ?: return
        page.reactivate()
        if (switcherOpen) uiHandler.postDelayed({ if (!closed) capturePreview(attached) }, 500L)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        siteActivity?.sample(visibility == VISIBLE)
        lineEvents.display(if (visibility == VISIBLE) page else null)
        if (visibility != VISIBLE) {
            attached?.invalidateMenuActions()
            if (privateMode) retirePrivateCompanion()
        } else if (!closed) {
            resumeAttachedPage()
            syncPrivateCompanion()
        }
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

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        siteActivity?.sample(isVisible)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) siteActivity?.interaction()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) siteActivity?.interaction()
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
        val wasDocked = dockedPages
        val available = if (width > 0) (width - paddingLeft - paddingRight) / resources.displayMetrics.density
            else resources.configuration.screenWidthDp.toFloat()
        wide = if (chromePreferences.lineLook) available >= WIDE_DP else available > WIDE_DP
        val position = effectiveAddressPosition()
        toolbar.place(position, chromePreferences.toolbarShortcut, wide, tabStrip, v12 = chromePreferences.v12Look, line = chromePreferences.lineLook)
        placeFindSlot(browserChrome, findSlot, toolbar.top, answers?.view ?: toolbar.bottom, chromePreferences.v12Look && !chromePreferences.lineLook)
        val slowParams = slowLoad.layoutParams as FrameParams
        val slowGravity = Gravity.CENTER_HORIZONTAL or
            (if (position == AddressBarPosition.TOP) Gravity.TOP else Gravity.BOTTOM)
        if (slowParams.gravity != slowGravity) {
            slowParams.gravity = slowGravity
            slowLoad.layoutParams = slowParams
        }
        renderWideTabs(tabs.snapshot)
        updateSidebar()
        if (fullscreenPage != null || pictureInPicture) updateChrome()
        else if (wasDocked != dockedPages) syncViews() else updateToolbar()
    }

    /** B43: the tablet rail and library sidebar of the v12 frames; never with the earlier look, on a phone or in fullscreen. */
    private fun updateSidebar() {
        placePageList()
        val show = wide && chromePreferences.v12Look && !chromePreferences.lineLook && fullscreenPage == null && !pictureInPicture
        sidebar.visibility = if (show) VISIBLE else GONE
        if (!show) return
        val actions = attached?.menuContext(MenuTarget.PAGE)?.let(menuRegistry::actions).orEmpty()
        val all = if (actions.any { it.id == MenuIds.BackToWorkspace }) actions
        else actions + MenuAction(MenuIds.BackToWorkspace, MenuGroup.WORKSPACE,
            resources.getString(R.string.browser_back_to_workspace)) { leaveBrowser() }
        val ids = all.map(MenuAction::id)
        if (ids == sidebarIds) return
        sidebarIds = ids
        sidebar.setActions(all)
    }

    private var sidebarIds = emptyList<String>()

    /** The same list moves between an overlay and a dock, retaining its editor, selection and menus. */
    private fun placePageList() {
        val pixels = (width - paddingLeft - paddingRight).takeIf { it > 0 }
            ?: dp(resources.configuration.screenWidthDp)
        val line = chromePreferences.lineLook && !privateLocked && fullscreenPage == null && !pictureInPicture
        val compact = line && pixels >= dp(700)
        dockedPages = compact && pixels >= dp(840) && switcherOpen && companionInset == 0
        val target = if (dockedPages) tabletPages else panes
        if (switcher.parent !== target) {
            (switcher.parent as? ViewGroup)?.removeView(switcher)
            // The address editor remains above the list when the list is over the page.
            target.addView(switcher, if (target === panes) minOf(2, target.childCount) else target.childCount)
        }
        val width = if (compact && !dockedPages) dp(312) else MATCH_PARENT
        val old = switcher.layoutParams as? FrameParams
        if (old == null || old.width != width || old.height != MATCH_PARENT || old.gravity != Gravity.START) {
            switcher.layoutParams = FrameParams(width, MATCH_PARENT, Gravity.START)
        }
        tabletPages.visibility = if (dockedPages) VISIBLE else GONE
        tabletScrim.visibility = if (compact && switcherOpen && !dockedPages) VISIBLE else GONE
        switcher.tablet(compact)
    }

    /** A wide assistant occupies page space while the browser's address remains across the window. */
    fun setCompanionInset(end: Int) {
        val wanted = if (chromePreferences.lineLook) end.coerceAtLeast(0) else 0
        if (companionInset == wanted) return
        if (wanted > 0 && dockedPages) switcherOpen = false
        companionInset = wanted
        val params = viewportArea.layoutParams as? LayoutParams ?: return
        params.marginEnd = wanted
        viewportArea.layoutParams = params
        placePageList()
        syncViews()
    }

    private fun effectiveAddressPosition() = when {
        chromePreferences.lineLook -> if (wide) AddressBarPosition.TOP else AddressBarPosition.BOTTOM
        wide && !chromePreferences.v12Look -> AddressBarPosition.TOP
        else -> chromePreferences.addressBarPosition
    }

    private fun startFaviconReader() {
        if (iconInstallStarted) return
        iconInstallStarted = true
        // BrowserPage has already opened its session on the normal foreground runtime.
        // Presentation can bind to that runtime, but cannot postpone or restart page creation.
        startIconReader({
            ManualTabIcons.install(activity, privateMode).accept({ extension ->
                uiHandler.post {
                    if (!closed) {
                        iconExtension = extension
                        activePages.values.forEach { it.bindFavicon() }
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

    internal fun connectSideOwner(window: MiniBrowserView): Boolean {
        if (closed || privateMode || !chromePreferences.lineLook || window.context !== activity) return false
        if (sideWindow !== window) sideWindow?.bindSideBySide(null)
        sideWindow = window
        return true
    }

    internal fun clearSideOwner(window: MiniBrowserView) {
        if (window !== sideWindow) return
        placeBeside(window, null, 0, false, null)
        sideWindow = null
    }

    internal fun acceptsSide(window: MiniBrowserView, id: String): Boolean =
        window === sideWindow && !closed && !privateMode && !privateLocked && chromePreferences.lineLook &&
            isShown && isAttachedToWindow && window.isShown && window.windowToken === windowToken &&
            !pageListCoversPage && !tabs.switchPending && !pictureInPicture && fullscreenPage == null &&
            popups.isEmpty() && companionInset == 0 && restorePanel == null && width >= dp(840) &&
            tabs.snapshot.selected != id && attached?.tabId == tabs.snapshot.selected &&
            tabs.snapshot.tabs.any { it.id == id }

    internal fun pairArea(window: MiniBrowserView, id: String): MiniBounds? {
        if (!acceptsSide(window, id) || viewportArea.width < dp(746) || viewportArea.height <= 0) return null
        viewportArea.getLocationInWindow(pageOrigin)
        window.getLocationInWindow(miniOrigin)
        val density = resources.displayMetrics.density
        return MiniBounds((pageOrigin[0] - miniOrigin[0]) / density, (pageOrigin[1] - miniOrigin[1]) / density,
            viewportArea.width / density, viewportArea.height / density)
    }

    internal fun placeBeside(window: MiniBrowserView, id: String?, reserved: Int, canPair: Boolean, focused: SidePage?) {
        if (sideWindow !== window) return
        val params = viewport.layoutParams as FrameParams
        if (params.rightMargin != reserved) {
            params.rightMargin = reserved
            viewport.layoutParams = params
        }
        if (sideId == id && sideFocus == focused && sideButton == canPair) return
        val badgeChanged = sideId != id
        sideId = id
        sideFocus = focused
        sideButton = canPair
        if (closed) return
        if (badgeChanged && switcherOpen) switcher.refresh()
        updateToolbar()
    }

    internal fun closeSidePage(window: MiniBrowserView, id: String): Boolean {
        if (!acceptsSide(window, id) || id != sideId || !activity.hasWindowFocus()) return false
        window.controller.returnTabToFull(id)
        SwitcherHost().close(listOf(id))
        return true
    }

    private fun toggleTwoPages() {
        val window = sideWindow ?: return
        val id = window.controller.selectedTab?.id ?: return
        if (!acceptsSide(window, id)) return
        if (!window.controller.pairing && dockedPages && viewportArea.width < dp(746)) {
            // Closing a 312dp sidebar changes the usable width at the next layout.
            val observer = viewportArea.viewTreeObserver
            observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val current = if (observer.isAlive) observer else viewportArea.viewTreeObserver
                    current.removeOnPreDrawListener(this)
                    if (!switcherOpen && id == window.controller.selectedTab?.id && acceptsSide(window, id)) {
                        window.chooseBeside(this@ManualTabView)
                    }
                    return true
                }
            })
            closeSwitcher()
        } else window.chooseBeside(this)
    }

    private fun focusedAction(action: SideAction, otherwise: () -> Unit) {
        if (sideFocus == null) otherwise() else sideWindow?.sideAction(action)
    }

    internal fun bindMiniTabs(provider: TabBadgeProvider, returnTab: (String) -> Unit, detach: () -> Unit) {
        if (privateMode || closed) return
        miniTabs?.takeUnless { it.provider === provider }?.detach?.invoke()
        miniTabs = MiniTabWindow(provider, returnTab, detach)
        setTabBadgeProvider(provider)
    }

    internal fun unbindMiniTabs(provider: TabBadgeProvider) {
        if (miniTabs?.provider === provider) miniTabs = null
        if (badgeProvider === provider) setTabBadgeProvider(null)
    }

    internal fun refreshTabBadges(provider: TabBadgeProvider) {
        if (!closed && badgeProvider === provider) switcher.refresh()
    }

    private data class MiniTabWindow(
        val provider: TabBadgeProvider,
        val returnTab: (String) -> Unit,
        val detach: () -> Unit,
    )

    private fun returnMiniTab(id: String) {
        miniTabs?.returnTab?.invoke(id)
    }

    fun setSendTabsToWeb(send: ((List<SelectedTab>) -> Unit)?) {
        if (!privateMode && !closed) sendToWeb = send
    }

    /** A host can route the switcher's Browser settings shortcut to its own screen. */
    fun setTabSettingsOpener(open: (() -> Unit)?) {
        if (!privateMode && !closed) tabSettingsOpener = open
    }

    fun openTabSwitcher() {
        if (closed || popups.isNotEmpty() || fullscreenPage != null || pictureInPicture) return
        privateSearchShowing = false
        if (privateLocked) {
            switcherOpen = true
            return
        }
        if (!switcherOpen) {
            capturePreview(attached)
            attached?.cancelOwnerInteraction()
            hideFind()
            omnibox.dismiss()
            browserSettingsDialog?.dismiss()
            navigationDialog?.dismiss()
            dismissMenuSurfaces()
            setAutoHidden(false)
            attached?.tabId?.let { id ->
                change { tabs.touch(id) }
                libraryTabTimes?.noteUse(id)
            }
        }
        switcherOpen = true
        syncViews()
        activePages.values.forEach { it.loadFavicon() }
    }

    fun onBackPressed(): Boolean = handleBack()

    /** Handles the focused UI first, then the current tab's navigation history. */
    fun handleBack(): Boolean {
        if (closed || privateLocked) return false
        readingWindow?.let { it.back(); return true }
        if (privateCompanionPanel != null) {
            hidePrivateCompanion()
            return true
        }
        if (activeSelection != null) {
            removeSelectionToolbar(clear = true)
            return true
        }
        if (omnibox.dismiss()) return true
        if (privateSearchShowing) {
            closePrivateSearch()
            return true
        }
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
        if (backInTab()) return true
        if (!chromePreferences.v12Look) return false
        exhaustedBack()
        return true
    }

    /** Internal launches may return to their host after the page, popups and overlays exhaust Back. */
    var onLeavePersonal: (() -> Boolean)? = null

    private fun exhaustedBack() {
        if (chromePreferences.lineLook && !privateMode && !closed && !privateLocked && !pageListCoversPage &&
            !omnibox.isShowing && popups.isEmpty() && !activity.isFinishing && !activity.isDestroyed &&
            isShown && windowVisibility == VISIBLE && activity.hasWindowFocus() &&
            onLeavePersonal?.invoke() == true) return
        leaveBrowser()
    }

    private fun backInTab(): Boolean {
        if (privateSearchShowing) {
            closePrivateSearch()
            return true
        }
        // R19: a popup is a transient surface; Back closes it before touching the tab's history.
        if (chromePreferences.v12Look) {
            popups.lastOrNull()?.let {
                dismissPopup(it)
                return true
            }
        }
        if (attached?.move(back = true) == true) return true
        val popup = popups.lastOrNull() ?: return false
        dismissPopup(popup)
        return true
    }

    private fun closeSwitcher() {
        switcherOpen = false
        activePages.values.forEach { it.cancelFavicon() }
        syncViews()
    }

    private fun change(action: () -> Unit): Boolean {
        if (closed || privateLocked || tabs.switchPending) return false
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
        if (closed || privateLocked || heldForSwitch != null) return
        // Initial attachment, a look change and newly available places all pass here.
        try {
            tabs.reopenWhenOff()
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
        }
        val snapshot = tabs.snapshot
        if (restorePanel?.recovery?.current(snapshot) == false) removeRestorePanel()
        snapshot.tabs.forEach { tab -> profileForTab(tab.id) }
        citedGroups.keys.removeAll { id -> snapshot.groups.none { it.id == id } }
        renderWideTabs(snapshot)
        prunePages()
        if (snapshot.selected == null) switcherOpen = true
        placePageList()
        val covered = switcherOpen && !dockedPages || omnibox.isShowing
        if (covered) siteActivity?.sample(false)
        browserChrome.importantForAccessibility = if (covered) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        // B43: the v12 focus bar and band are not under browserChrome; hide them from TalkBack while a layer covers them.
        for (bar in listOf<View>(toolbar.top, toolbar.bottom)) {
            bar.importantForAccessibility = if (covered) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        browserChrome.importantForAutofill = if (covered || privateMode) IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        else IMPORTANT_FOR_AUTOFILL_AUTO
        if (switcherOpen) {
            // Keep the current SurfaceView attached while the switcher's opaque layer covers it.
            switcher.show()
            switcher.refresh()
        } else switcher.hide()
        if (!switcherOpen || dockedPages) {
            browserChrome.visibility = VISIBLE
            val selected = snapshot.tabs.firstOrNull { it.id == snapshot.selected }
            val page = popups.lastOrNull() ?: selected?.takeIf { restorePanel == null }?.let { tab ->
                activePages.getOrPut(tab.id) { Page(tab.id, tabStartAddress(tab), tab.title) }
            }
            if (page != null) showPage(page)
            siteActivity?.sample()
        }
        updateUndo()
        updateToolbar()
        windowPair?.others?.listShown(switcherOpen)
        windowPair?.ownTabsChanged()
    }

    private fun prunePages() {
        if (heldForSwitch != null) return
        val openId = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        trailOpener.prune(openId)
        // B49 retires a root on last close. Legacy Undo keeps the live document until expiry.
        val retained = if (hasPrivateRoots) emptyList() else undo?.entry?.tabs?.map(ManualTab::id).orEmpty()
        if (miniTabs != null) (activePages.keys - openId).forEach(::returnMiniTab)
        if (attached?.tabId?.let { it !in openId } == true) detachPage()
        activePages.forEach { (id, page) ->
            if (id in openId || id in retained) page.setRetainedForUndo(id !in openId)
        }
        val away = tabs.snapshot.parked.mapTo(mutableSetOf()) { it.value.id }
        if (!privateMode && chromePreferences.lineLook) {
            val secured = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            val unlocked = activity.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == false
            if (!secured && unlocked) for (id in away) {
                val page = activePages[id] ?: continue
                if (!page.released && page.profile.kind == TabProfileKind.PERSONAL && !page.switchingProfile) {
                    page.preview?.takeUnless { it.isRecycled }?.let { putAwayPictures.put(id, it) }
                }
            }
            putAwayPictures.snapshot().keys.filterNot { it in away || it in openId }
                .forEach(putAwayPictures::remove)
        }
        (activePages.keys - openId - retained.toSet()).forEach { id ->
            activePages.remove(id)?.let(::closePage)
        }
        tabProfiles.keys.retainAll(openId + retained)
        // A failed restore leaves the durable rows authoritative. The temporary fallback
        // tray cannot decide that any of their original identities became obsolete.
        if (!restoreFailed) personalProfileRecords?.retain(openId + retained +
                tabs.snapshot.recentlyClosed.flatMap { entry -> entry.tabs.map(ManualTab::id) } +
                listOfNotNull(tabs.snapshot.switchRecovery?.tab?.id))
    }

    private fun detachPage(retainOwner: ManualPageFeatures? = null) {
        if (privateMode) retirePrivateCompanion()
        val page = attached ?: return
        if (page.features === retainOwner) {
            page.cancelSiteInteraction()
            page.invalidateMenuActions()
            page.dismissEditorSelection()
        } else page.cancelOwnerInteraction()
        leaveFullscreen()
        hideFind()
        viewport.removeAllViews()
        attached = null
        siteActivity?.sample(false)
        // A locked or closed tray may not render another page to replace these bindings.
        if (boundProfileSwitch === page) {
            boundProfileSwitch = null
            boundProfileFlag = null
            toolbar.setProfileSwitch(null)
        }
        if (popupOrigin.hasOnClickListeners()) popupOrigin.setOnClickListener(null)
        popupOrigin.visibility = GONE
        syncPageTools()
    }

    private data class PendingClose(val entry: ClosedTabs, val label: Int)

    private fun rememberUndo(entry: ClosedTabs?, label: Int) {
        if (entry == null) return
        uiHandler.removeCallbacks(expireUndo)
        if (privateMode && chromePreferences.lineLook) { undoWindow.clear(); return }
        val base = if (chromePreferences.lineLook) 6_000L else UNDO_MILLIS
        val timeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                ?.getRecommendedTimeoutMillis(
                    base.toInt(),
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
                        android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS,
                )?.toLong() ?: base
        } else base
        undoWindow.offer(PendingClose(entry, label), timeout)
        uiHandler.postDelayed(expireUndo, timeout)
    }

    private fun clearUndo() {
        uiHandler.removeCallbacks(expireUndo)
        undoWindow.clear()
        prunePages()
        updateUndo()
        // B7 ends the empty Private host. Keep the last page only for its Undo window,
        // then close the host so a later Private entry starts with a fresh session.
        if (!closed && privateMode && heldForSwitch == null && tabs.snapshot.tabs.isEmpty()) activity.finish()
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
        if (switcherOpen && chromePreferences.lineLook) {
            undoBar.visibility = GONE
            switcher.lineUndo(pending?.entry)
            return
        }
        undoBar.visibility = if (pending != null && fullscreenPage == null && !pictureInPicture && !omnibox.isShowing) {
            undoMessage.setText(pending.label)
            VISIBLE
        } else GONE
    }

    internal fun currentPrivateSystemOwner(): ManualPageFeatures? = attached?.takeIf {
        privateMode && !closed && !privateLocked && !pageListCoversPage && !it.released &&
            it.browser != null && !it.navigation.atNativeHome && it.failure == null
    }?.features

    /** Only the dedicated host may open this gate, after unlock and foreground admission. */
    internal fun setPrivateCompanionVisible(visible: Boolean) {
        privateCompanionVisible = privateMode && visible && !closed && !privateLocked
        syncPrivateCompanion()
    }

    /** Called on the owner UI thread immediately before a new Binder OPEN. */
    internal fun admitsPrivateCompanion(candidate: PrivateCompanionBridge): Boolean =
        privateCompanionBinding.current === candidate && privateStoppedTab == null &&
            currentPrivateCompanionTab() == candidate.tab

    private fun currentPrivateCompanionTab(): PrivateCompanionTab? {
        if (!privateMode || !privateCompanionVisible || closed || privateLocked || pageListCoversPage ||
            omnibox.isShowing || fullscreenPage != null || pictureInPicture || !isAttachedToWindow ||
            windowVisibility != VISIBLE || !isShown) return null
        val page = attached?.takeUnless { it.released || it.switchingProfile || it.profile.kind != TabProfileKind.PRIVATE }
            ?: return null
        if (page.tabId != null && tabs.snapshot.tabs.none { it.id == page.tabId }) return null
        if (page.tabId == null && popups.lastOrNull() !== page) return null
        return PrivateCompanionTab(page.profile.ref, page.profile.version)
    }

    private fun privateCompanionAvailable(): Boolean {
        val tab = currentPrivateCompanionTab() ?: return false
        return privateStoppedTab == tab || (privateCompanionBinding.tab == tab && privateCompanionBinding.current?.ready == true)
    }

    private fun hidePrivateCompanion() {
        uiHandler.removeCallbacks(privateRefresh)
        val panel = privateCompanionPanel ?: return
        privateCompanionPanel = null
        panel.erase()
        (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.hideSoftInputFromWindow(panel.windowToken, 0)
        viewportArea.removeView(panel)
        coverBar(panel, false)
        viewport.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    // The panel's Close is a real live-thread boundary, not merely a hidden view.
    // Keep the Private tab eligible for a fresh, empty Binder session afterward.
    private fun closePrivateCompanion() {
        retirePrivateCompanion()
        syncPrivateCompanion()
    }

    private fun retirePrivateCompanion() {
        hidePrivateCompanion()
        privateCapture?.suspendPrivateText()
        privateCapture = null
        privateCompanionBinding.clear()
        privateOpenOnReady = false
        privateStoppedTab = null
        toolbar.setPrivateCompanionAvailable(false)
    }

    private fun syncPrivateCapture() {
        val tab = currentPrivateCompanionTab()
        val bridge = privateCompanionBinding.current
        val page = attached
        val session = page?.session?.takeIf { page.hasWebDocument && it.isOpen }
        if (tab == null || bridge?.ready != true || bridge.tab != tab || page == null || session == null) {
            privateCapture?.suspendPrivateText()
            privateCapture = null
            return
        }
        if (privateCapture?.session === session) return
        privateCapture?.suspendPrivateText()
        privateCapture = page.privateTextCapture?.takeIf { it.session === session }
            ?: CompanionGecko(session, uiHandler, privateAccess, java.util.concurrent.Executor { it.run() }) {
                val current = currentPrivateCompanionTab()
                current != null && attached === page && page.session === session &&
                    privateCompanionBinding.current?.let { it.ready && it.tab == current } == true
            }.also { page.privateTextCapture = it }
    }

    private fun syncPrivateCompanion() {
        if (!privateMode) return
        val next = currentPrivateCompanionTab()
        if (privateStoppedTab != null && privateStoppedTab != next) privateStoppedTab = null
        if (next != null && privateStoppedTab == next) return
        if (privateCompanionBinding.tab != next) {
            retirePrivateCompanion()
            privateCompanionBinding.select(next) { tab ->
                PrivateCompanionBridge(activity, tab, onLost = {
                    if (privateCompanionBinding.tab == tab) {
                        hidePrivateCompanion()
                        privateCapture?.suspendPrivateText()
                        privateCapture = null
                        toolbar.setPrivateCompanionAvailable(false)
                    }
                }, onReady = {
                    if (currentPrivateCompanionTab() == tab && privateCompanionBinding.tab == tab) {
                        toolbar.setPrivateCompanionAvailable(true)
                        syncPrivateCapture()
                        updateSidebar()
                        if (privateOpenOnReady) {
                            privateOpenOnReady = false
                            showPrivateCompanion()
                        }
                    }
                }).also { it.bind() }
            }
        }
        syncPrivateCapture()
        toolbar.setPrivateCompanionAvailable(privateCompanionAvailable())
    }

    private fun showPrivateCompanion(): PrivateCompanionPanel? {
        val tab = currentPrivateCompanionTab() ?: return null
        if (privateStoppedTab == tab) {
            privateStoppedTab = null
            syncPrivateCompanion()
            privateOpenOnReady = true
            return null
        }
        privateCompanionPanel?.let { return it }
        val bridge = privateCompanionBinding.current?.takeIf { it.ready && it.tab == tab } ?: return null
        val feed = bridge.view(tab, chromePreferences.lineLook) ?: return null
        val page = attached ?: return null
        val number = tab.ref.removePrefix("tab-").toIntOrNull()
            ?: (tabs.snapshot.tabs.indexOfFirst { it.id == page.tabId } + 1).coerceAtLeast(1)
        val panel = PrivateCompanionPanel(activity, number, privateCapture?.isReady == true,
            page.navigation.atNativeHome && bridge.canStartTask,
            send = { kind, value, context, origin ->
                currentPrivateCompanionTab() == tab && privateCompanionBinding.current === bridge &&
                    bridge.send(tab, kind, value, context, origin)
            },
            askPage = { stagePrivateContext(PrivateCompanionEventKind.ASK_PAGE, null) },
            hide = ::closePrivateCompanion,
            stop = {
                retirePrivateCompanion()
                privateStoppedTab = tab
                toolbar.setPrivateCompanionAvailable(true)
            })
        privateCompanionPanel = panel
        if (chromePreferences.lineLook) coverBar(panel, true)
        viewport.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        viewportArea.addView(panel, FrameParams(MATCH_PARENT, MATCH_PARENT))
        panel.render(feed.events, feed.state)
        uiHandler.post(privateRefresh)
        return panel
    }

    private fun canAskPrivateContext(context: MenuContext): Boolean {
        val page = attached ?: return false
        val tab = currentPrivateCompanionTab() ?: return false
        if (context.target == MenuTarget.LINK && (!chromePreferences.lineLook ||
                privateLinkWords(context.linkText, context.linkUrl) == null)) return false
        return context.isPrivate && page.hasWebDocument && context.url == page.actionAddress &&
            privateCompanionBinding.current?.let { it.ready && it.tab == tab } == true &&
            privateCapture?.isReady == true
    }

    /** Page authority stays on the phone. Never pass the private source page, title or context to the relay. */
    private fun askPrivateLink(context: MenuContext) {
        val page = attached ?: return
        val stamp = PageStamp(page)
        val tab = currentPrivateCompanionTab() ?: return
        val bridge = privateCompanionBinding.current?.takeIf { it.ready && it.tab == tab } ?: return
        val words = privateLinkWords(context.linkText, context.linkUrl) ?: return
        val uri = webUri(page.actionAddress ?: return) ?: return
        val origin = java.net.URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val panel = showPrivateCompanion() ?: return
        if (!bridge.authorizePage(tab, origin) || !stamp.isCurrent() || !canAskPrivateContext(context) ||
            privateCompanionBinding.current !== bridge ||
            !bridge.send(tab, PrivateCompanionEventKind.MESSAGE, words)) panel.unavailable()
    }

    private fun stagePrivateContext(kind: PrivateCompanionEventKind, quote: String?) {
        val page = attached ?: return
        val stamp = PageStamp(page)
        val tab = currentPrivateCompanionTab() ?: return
        val bridge = privateCompanionBinding.current?.takeIf { it.ready && it.tab == tab } ?: return
        val capture = privateCapture ?: return
        val address = page.actionAddress ?: return
        val uri = webUri(address) ?: return
        val origin = java.net.URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val panel = showPrivateCompanion() ?: return
        if (!bridge.authorizePage(tab, origin) || !stamp.isCurrent()) {
            panel.unavailable()
            return
        }
        panel.preparing()
        val request = if (kind == PrivateCompanionEventKind.SELECTION) CaptureRequest.Selection(quote)
            else CaptureRequest.Page(visibleOnly = true)
        val current = {
            stamp.isCurrent() && currentPrivateCompanionTab() == tab &&
                privateCompanionBinding.current === bridge && privateCapture === capture
        }
        capture.preparePrivateText(CompanionTab(tab.ref, tab.ref, address), request).whenComplete { draft, failure ->
            uiHandler.post {
                if (privateCompanionPanel !== panel || !current()) return@post
                val text = draft?.text?.takeIf { it.isNotBlank() }
                if (failure != null || draft == null || text == null) panel.unavailable()
                else {
                    val context = listOf(draft.safeTitle, draft.safeUrl, text).filter { it.isNotBlank() }.joinToString("\n").take(6000)
                    panel.stage(kind, context, origin, current)
                }
            }
        }
    }

    internal fun refreshPrivateThumbnails() {
        if (!privateMode || !switcherOpen || !canRenderThumbnails()) return
        activePages.forEach { (id, page) -> switcher.updatePreview(id, page.preview) }
    }

    internal fun privatePageCount(): Int = if (privateMode) tabs.snapshot.tabs.size else 0

    internal fun setPrivateLocked(locked: Boolean, retainOwner: ManualPageFeatures? = null) {
        if (!privateMode || closed || privateLocked == locked) return
        privateLocked = locked
        if (locked) lineEvents.display(null)
        if (locked) {
            setPrivateCompanionVisible(false)
            windowPair?.others?.listShown(false)
        }
        if (!locked) {
            change { tabs.initialize() }
            activePages.values.forEach { it.loadFavicon() }
            return
        }
        dismissMenuSurfaces()
        navigationDialog?.dismiss()
        browserSettingsDialog?.dismiss()
        switcher.hide()
        detachPage(retainOwner)
        omnibox.dismiss()
        browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        notices.visibility = GONE
        updateUndo()
        if (closed) return
        faviconCache.clear()
        (activePages.values + popups).forEach { it.invalidatePreview(); it.clearFavicon() }
        browserChrome.visibility = INVISIBLE
        browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    internal fun openPrivateAddresses(addresses: List<String>, origin: TabTransferOrigin? = null): Set<Int> {
        if (!privateMode || closed || privateLocked || origin?.switching == true) return emptySet()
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
                activePages.remove(vacant.id)?.let(::closePage)
                tabs.remember(vacant.id, address)
                tabs.touch(vacant.id)
                activePages[vacant.id] = Page(vacant.id, address, checkInitialAttachment = true, profile = newProfile(incoming = origin))
                accepted.add(index)
                valid.drop(1)
            } else valid
            vacantPrivateId = null
            val previousIds = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
            tabs.openAddresses(remaining.map { it.second }).mapTo(accepted) { remaining[it].first }
            tabs.snapshot.tabs.filterNot { it.id in previousIds }.forEach { tab ->
                activePages[tab.id] = Page(tab.id, tab.address, checkInitialAttachment = true,
                    profile = newProfile(incoming = origin.takeIf { addresses.size == 1 }))
            }
        }
        return accepted
    }

    /** The Private window that is still open can switch back here after the owner turned the setting for new tabs off. */
    private fun takesProfileSwitch(): Boolean =
        chromePreferences.profileRoutingEnabled() || (!privateMode && OneWindow.on(activity))

    /** Only a source held off-tray can transfer its ref. Both receiving trays use this path. */
    internal fun stageProfileSwitch(origin: TabTransferOrigin, deadline: Long, sourceCurrent: () -> Boolean,
        reuseSeed: Boolean = false): PublishHome? {
        if (closed || privateLocked || activity.isFinishing || activity.isDestroyed || !origin.switching ||
            !takesProfileSwitch() || (privateMode && !hasPrivateRoots) ||
            popups.isNotEmpty() || !canOpenTab() || tabProfiles.values.any { it.ref == origin.ref } ||
            activePages.values.any { it.switchingProfile }) return null
        val seed = if (reuseSeed) vacantPrivateId ?: return null else null
        val previous = attached
        val navigation = previous?.navigationRevision
        val address = previous?.displayAddress
        val reservation = try {
            tabs.reserveSwitchHome(seed) ?: return null
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
            return null
        }
        return settle@{ commit ->
            if (closed) return@settle false
            val current = commit != null && sourceCurrent() && !activity.isFinishing && !activity.isDestroyed &&
                !privateLocked && previous === attached && previous?.navigationRevision == navigation &&
                previous?.displayAddress == address && takesProfileSwitch()
            val id = checkNotNull(reservation.selected)
            var incoming: TabProfile? = null
            val committed = try {
                tabs.commitSwitchHome(reservation, commit.takeIf { current }) prepare@{
                    val next = newProfile(incoming = origin)
                    incoming = next
                    try {
                        personalProfileRecords?.write(id, next)
                    } catch (_: RuntimeException) {
                        showNotice(R.string.tab_save_failed)
                        return@prepare false
                    }
                    // Validate after storage. commitSwitchHome then requests a synchronous
                    // source decision before making the blank visible in this UI turn.
                    SystemClock.elapsedRealtime() < deadline && sourceCurrent()
                }
            } catch (_: IOException) {
                showNotice(R.string.tab_save_failed)
                false
            }
            flushSwitchMetadata()
            if (!committed) {
                incoming?.let { personalProfileRecords?.discardUnpublished(id, it) }
                if (reuseSeed) activity.finish()
                return@settle false
            }
            browserSettingsDialog?.dismiss()
            siteInformationDialog?.dismiss()
            navigationDialog?.dismiss()
            dismissMenuSurfaces()
            omnibox.dismiss()
            vacantPrivateId = null
            activePages.remove(id)?.let(::closePage)
            activePages[id] = Page(id, profile = checkNotNull(incoming), identitySaved = !privateMode)
            closeSwitcher()
            if (tabs.switchNeedsSave) showNotice(R.string.tab_save_failed)
            true
        }
    }

    internal fun setPrivateStartPage(address: String) {
        if (privateMode && !closed) startPage = webAddress(address)?.toASCIIString() ?: return
    }

    internal fun showPrivatePage() {
        if (privateMode && !closed) closeSwitcher()
    }

    private fun renderWideTabs(snapshot: TabSnapshot) {
        if (!wide || chromePreferences.lineLook) return
        wideTabs.removeAllViews()
        snapshot.tabs.forEachIndexed { index, tab ->
            val label = activePages[tab.id]?.let(::pageTitle)?.takeUnless { it == resources.getString(R.string.tab_loading) }
                ?: if (tab.address == NATIVE_NEW_TAB_ADDRESS || tab.address == BLANK_TAB_ADDRESS) {
                    resources.getString(R.string.new_tab)
                }
                else tab.title.ifBlank { tab.host ?: tabNumber(index) }
            wideTabs.addView(tabButton(label, tab.id == snapshot.selected) {
                if (popups.isEmpty()) selectFullTab(tab.id)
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
            if (privateMode) retirePrivateCompanion()
            capturePreview(attached)
            attached?.cancelOwnerInteraction()
            leaveFullscreen()
            hideFind()
            navigationDialog?.dismiss()
            omnibox.dismiss()
            setAutoHidden(false, animate = false)
            page.scroll.resetMovement()
            attached = page
            siteActivity?.sample()
            if (!privateMode && page.tabId != null) {
                val previous = lastForegroundTabId
                if (previous != null && previous != page.tabId) libraryTabTimes?.noteUse(page.tabId)
                lastForegroundTabId = page.tabId
            }
            renderPage(page)
            page.reactivate()
            page.inspectMissingPage()
        }
        updateToolbar()
        if (page.failure?.type == BrowserError.OFFLINE && connection != null) uiHandler.post {
            if (attached === page) retryVisibleOffline()
        }
        if (privateMode) onSystemOwnerReady()
    }

    private fun renderPage(page: Page) {
        viewport.removeAllViews()
        val failure = page.failure
        when {
            failure != null -> viewport.addView(
                if (chromePreferences.lineLook) lineErrorPage(activity, failure, !privateMode, explain = { answer ->
                    val stamp = PageStamp(page)
                    val store = history
                    if (privateMode || store == null) answer(NameEvidence())
                    else if (stamp.isCurrent() && failure === page.failure && failure.type == BrowserError.SAFE_BROWSING) {
                        store.query({ LookAlike.check(failure.address, privateMode = false) { shortcutVisits() } }) { result ->
                            if (stamp.isCurrent() && failure === page.failure && chromePreferences.lineLook) {
                                answer(result.getOrDefault(NameEvidence()))
                            }
                        }
                    }
                }) { choice ->
                    if (attached === page && page.failure === failure && !privateLocked && !closed && !switcherOpen) {
                        when (choice) {
                            LineRecovery.BACK, LineRecovery.RETURN -> if (!page.move(back = true)) page.showHome()
                            LineRecovery.NOW, LineRecovery.OPEN -> actOnError(page, failure)
                            LineRecovery.RETRY -> failure.address?.let(::navigate)
                            LineRecovery.CLOSE -> page.tabId?.let { SwitcherHost().close(listOf(it)) } ?: dismissPopup(page)
                            LineRecovery.SEARCH -> failure.address?.let(::webAddress)?.host
                                ?.let(chromePreferences::searchAddress)?.let(::navigate)
                            LineRecovery.SAVED -> if (!privateMode) openLibrary(LibraryPage.READING_LIST, savedFirst = true)
                            LineRecovery.EDIT -> openOmnibox()
                            LineRecovery.FRONT -> siteFront(failure.address)?.let(::navigate)
                            LineRecovery.ARCHIVE -> if (chromePreferences.lineLook && failure.missing &&
                                    failure.type == BrowserError.NETWORK && !privateMode &&
                                    !activity.isFinishing && !activity.isDestroyed && activity.hasWindowFocus() &&
                                    isAttachedToWindow && isShown && windowVisibility == VISIBLE && !pictureInPicture &&
                                    !omnibox.isShowing && !pageListCoversPage) {
                                    archiveAddress(failure.address, personal = true)?.let(::navigate)
                                }
                            LineRecovery.VISIT -> if (!privateMode) failure.nearby?.let { navigate("https://$it/") }
                        }
                    }
                } else browserErrorPage(activity, failure) { if (attached === page) actOnError(page, failure) },
                FrameParams(MATCH_PARENT, MATCH_PARENT),
            )
            page.navigation.atNativeHome -> viewport.addView(
                if (privateSearchShowing && privateMode && chromePreferences.v12Look)
                    V12PrivateSearchPage(activity, ::closePrivateSearch, ::submitPrivateSearch)
                else homePage.value,
                FrameParams(MATCH_PARENT, MATCH_PARENT),
            )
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

    internal fun openNewTab(
        address: String? = null,
        checkInitialAttachment: Boolean = false,
        reusePrivateSeed: Boolean = false,
    ) {
        if (closed || privateLocked) return
        if (!privateMode && address == null && chromePreferences.profileRoutingEnabled()) {
            PrivateTabsActivity.openNewTab(activity)
            return
        }
        if (!canOpenTab()) return
        val opener = attached?.profile?.takeIf { address != null }
        val behindPopup = !retirePopups()
        // A newly created Private tray already has one selected tab. Claim it for this first launch.
        val seed = if (reusePrivateSeed && !behindPopup) vacantPrivateId else null
        val waiting = address?.takeIf { behindPopup }?.let(::webAddress)?.toASCIIString()
        val current = tabs.snapshot.selected
        val homepage = if (address != null || privateMode) null else {
            when (val choice = browserPreferences[BrowserPreferences.Homepage]) {
                Homepage.LemmaNewTab -> null
                Homepage.Blank -> BLANK_TAB_ADDRESS
                is Homepage.Url -> choice.value
            }
        }
        val opened = change {
            when {
                seed != null -> tabs.remember(seed, NATIVE_NEW_TAB_ADDRESS)
                waiting != null -> tabs.openAddresses(listOf(waiting))
                homepage != null -> tabs.openAddresses(listOf(homepage))
                else -> tabs.open(nativeHome = true)
            }
            val id = tabs.snapshot.selected
            if (siteActivity != null && homepage != null && homepage != BLANK_TAB_ADDRESS && id != null && id != current) {
                activePages[id] = Page(id, homepage).apply { ownerOpenIdentity = siteActivity?.identity }
            }
            if (opener != null && id != null && id != current && seed == null) {
                activePages[id] = Page(id, waiting, profile = newProfile(opener))
            }
        }
        if (!opened || (seed == null && current == tabs.snapshot.selected)) return
        vacantPrivateId = null
        if (behindPopup) {
            // The pop-up stays the visible page. The new tab loads when the Owner closes the pop-up.
            closeSwitcher()
            showNotice(R.string.popup_kept)
            return
        }
        closeSwitcher()
        if (address != null) navigate(address, checkInitialAttachment) else if (homepage == null) openOmnibox()
    }

    private fun tabStartAddress(tab: ManualTab): String? =
        if (tab.address == BLANK_TAB_ADDRESS) BLANK else manualTabStartAddress(tab, startPage)

    private fun openHomeLink(address: String, destination: NewTabDestination) {
        when (destination) {
            NewTabDestination.CURRENT_TAB -> navigate(address)
            NewTabDestination.NEW_TAB -> openNewTab(address)
            NewTabDestination.PRIVATE_TAB -> PrivateTabsActivity.open(activity, address)
        }
    }

    private fun swipeTab(direction: Int) {
        if (popups.isEmpty() && !pageListCoversPage && !omnibox.isShowing) change {
            val before = tabs.snapshot.selected
            val selected = tabs.snapshot.tabs.firstOrNull { it.id == before }
            val group = selected?.takeIf { chromePreferences.lineLook && !it.pinned && preferences.tabGroupsEnabled }?.groupId
            if (group == null) tabs.selectAdjacent(direction)
            else {
                val members = tabs.snapshot.tabs.filter { it.groupId == group && !it.pinned }
                members.getOrNull(members.indexOf(selected) + direction)?.let { tabs.select(it.id) }
            }
            tabs.snapshot.selected?.takeIf { it != before }?.let(::returnMiniTab)
        }
    }

    private fun toggleTrayOrClosePopup() {
        val popup = popups.lastOrNull()
        if (popup != null) dismissPopup(popup)
        else openTabSwitcher()
    }

    private fun showOmnibox(forAsk: Boolean) {
        if (forAsk && chromePreferences.v12Look) return
        if (closed || privateLocked || pageListCoversPage || (attached == null && restorePanel == null) || omnibox.isShowing) return
        if (fullscreenPage != null || pictureInPicture) return
        siteInformationDialog?.dismiss()
        attached?.invalidateMenuActions()
        attached?.dismissEditorSelection()
        hideFind()
        setAutoHidden(false)
        browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        omnibox.showAskStatus(answers?.status)
        siteActivity?.sample(false)
        omnibox.show(if (forAsk) null else attached?.displayAddress, effectiveAddressPosition(), toolbar.focusTarget)
        if (chromePreferences.lineLook) updateToolbar()
        if (forAsk) findViewById<EditText>(R.id.browser_address)?.apply {
            setText(ASK_PREFIX)
            setSelection(text.length)
        }
        syncPageTools()
        syncPrivateCompanion()
        updateUndo()
    }

    private fun afterOmniboxDismissed() {
        if (!closed && chromePreferences.lineLook) updateToolbar()
        siteActivity?.sample()
        if (!privateLocked && !pageListCoversPage) {
            browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (!privateMode) browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_AUTO
        }
        ask?.hide()
        syncPageTools()
        syncPrivateCompanion()
        updateUndo()
    }

    private fun omniboxTabs(): List<OmniboxTab> = tabs.snapshot.tabs.mapIndexed { index, row ->
        // Open in new tab stores the address before the background tab gets a Gecko session.
        val page = activePages[row.id]?.takeUnless { it !== attached && it.awaitingFirstWebLoad }
        val address = if (page == null) tabStartAddress(row) else page.actionAddress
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
        selectFullTab(id)
    }

    private fun selectFullTab(id: String, touchIfSelected: Boolean = false): Boolean = change {
        if (touchIfSelected && tabs.snapshot.selected == id) tabs.touch(id) else tabs.select(id)
        if (tabs.snapshot.selected == id) returnMiniTab(id)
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

    private fun navigate(location: String) = navigate(location, checkInitialAttachment = false)

    private fun navigate(location: String, checkInitialAttachment: Boolean) {
        val target = webAddress(location)?.toASCIIString() ?: return
        privateSearchShowing = false
        if (restorePanel != null && !closed && !privateLocked && !pageListCoversPage) {
            openNewTab(target, checkInitialAttachment = checkInitialAttachment)
            return
        }
        val page = attached ?: return
        if (closed || privateLocked || pageListCoversPage) return
        vacantPrivateId = null
        page.tabId?.let { id ->
            change { tabs.touch(id) }
            libraryTabTimes?.noteUse(id)
        }
        omnibox.dismiss()
        hideFind()
        setAutoHidden(false)
        page.navigate(target, checkInitialAttachment)
        if (attached === page) acceptTrailSource(page.tabId)
    }

    private fun pageGestures(): LinePageGestures.Target? {
        if (!chromePreferences.lineLook || !activity.hasWindowFocus()) return null
        val page = attached ?: return null
        val stamp = PageStamp(page)
        if (!stamp.isCurrent() || !page.hasWebDocument || page.isLoading) return null
        val document = page.tools ?: return null
        val size = pageTools.gestureSize(document) ?: return null
        val generation = document.generation
        val address = document.url ?: return null
        fun current() = stamp.isCurrent() && activity.hasWindowFocus() && !page.isLoading && page.failure == null &&
            chromePreferences.lineLook && document === page.tools && document.generation == generation &&
            document.url == address && page.hasWebDocument
        return LinePageGestures.Target(
            current = ::current,
            atTop = { page.scroll.atTop },
            textSize = size,
            classify = document.source::classify,
            reload = { if (current() && page.scroll.atTop) reloadOrStop() },
            resize = resize@{ requested ->
                if (!current() || pageTools.gestureSize(document) != size) return@resize
                val changed = pageTools.resizeText(document, requested) ?: return@resize
                if (changed != size) {
                    setAutoHidden(false)
                    note(resources.getString(R.string.line_spread_text, changed),
                        resources.getString(R.string.line_spread_back, size)) {
                        if (current() && pageTools.gestureSize(document) == changed) pageTools.resizeText(document, size)
                    }
                }
            },
        )
    }

    private fun reloadOrStop() {
        val page = attached ?: return
        if (page.isLoading) {
            page.stop()
        } else {
            val failure = page.failure
            if (failure != null) {
                if (failure.crashed && chromePreferences.v12Look) actOnError(page, failure)
                else if (failure.isRetryable()) failure.address?.let(::navigate)
            } else {
                hideFind()
                page.browser?.let { browser ->
                    page.tabId?.let { libraryTabTimes?.noteUse(it) }
                    page.tabId?.let { siteActivity?.request(it, SiteNavigation.RELOAD) }
                    browser.reload()
                }
            }
        }
    }

    private fun actOnError(page: Page, failure: BrowserFailure) {
        when (failure.type) {
            BrowserError.OFFLINE, BrowserError.DNS, BrowserError.NETWORK -> {
                if (failure.crashed && chromePreferences.v12Look) {
                    page.closeBrowser()
                    failure.address?.let { page.navigate(it, false) } ?: page.showHome()
                } else failure.address?.let(::navigate)
            }
            BrowserError.CERTIFICATE -> showSiteInformation()
            BrowserError.RULE, BrowserError.SAFE_BROWSING -> if (!page.move(back = true)) page.showHome()
        }
    }

    private fun BrowserFailure.isRetryable() = type in setOf(BrowserError.OFFLINE, BrowserError.DNS, BrowserError.NETWORK)

    private fun showNavigationHistory(back: Boolean): Boolean {
        val page = attached ?: return false
        val entries = page.navigation.list(back, resources.getString(R.string.new_tab))
        if (chromePreferences.lineLook) {
            val stamp = PageStamp(page)
            val now = page.displayAddress?.let(::webAddress)?.host
            fun select(action: () -> Unit) {
                if (stamp.isCurrent()) {
                    navigationDialog?.dismiss()
                    navigationDialog = null
                    action()
                }
            }
            val rows = mutableListOf<View>()
            if (back) page.tabId?.let { trailOpener.source(it, privateMode) }?.let { source ->
                val time = android.text.format.DateFormat.getTimeFormat(activity).format(java.util.Date(source.openedAt))
                rows += LineRows.row(activity, resources.getString(R.string.line_trail_link_in, source.label),
                    resources.getString(R.string.line_trail_opener_at, time), Signs.drawable.line_icon_link)
            }
            if (now != null) rows += LineRows.row(activity, page.title.ifBlank { now },
                resources.getString(R.string.line_now_site, now), Signs.drawable.line_trail_now)
            for (entry in entries) {
                val site = webAddress(entry.address)?.host
                rows += LineRows.row(activity, entry.title.ifBlank { site ?: resources.getString(R.string.new_tab) },
                    site, Signs.drawable.line_trail_earlier) {
                    select {
                        if (entry in page.navigation.list(back, resources.getString(R.string.new_tab))) page.jump(entry)
                    }
                }
            }
            if (back && !privateMode && page.tabId != null && preferences.tabGroupsEnabled) {
                val custom = chromePreferences.customSearchUrl
                val trail = TrailPages.prepare(entries, privateMode, custom)
                if (trail != null) rows += LineRows.row(activity, resources.getString(R.string.line_trail_keep),
                    icon = Signs.drawable.line_icon_folder) {
                    select {
                        nameTrail(trail) {
                            stamp.isCurrent() && chromePreferences.lineLook && preferences.tabGroupsEnabled &&
                                chromePreferences.customSearchUrl == custom &&
                                page.navigation.list(true, resources.getString(R.string.new_tab)) == entries
                        }
                    }
                }
            }
            if (history != null) rows += LineRows.row(activity, resources.getString(R.string.line_menu_all_history),
                icon = Signs.drawable.line_icon_clock) { select { openLibrary(LibraryPage.HISTORY) } }
            if (rows.isEmpty()) return false
            showNavigationDialog(LineSheet(activity, resources.getString(R.string.line_menu_trail),
                LineRows.list(activity, rows)))
            return true
        }
        if (entries.isEmpty()) return false
        val labels = entries.map { entry ->
            val address = geckoWebAddress(entry.address)?.toASCIIString()
            entry.title.ifBlank { address ?: resources.getString(R.string.tab_loading) }
        }.toTypedArray()
        showNavigationDialog(V12AlertBuilder(activity)
            .setTitle(if (back) R.string.browser_back_history else R.string.browser_forward_history)
            .setItems(labels) { _, index -> if (attached === page) page.jump(entries[index]) }
            .setNegativeButton(android.R.string.cancel, null)
            .create())
        return true
    }

    private fun nameTrail(trail: TrailPages, current: () -> Boolean) {
        if (privateMode || !current()) return
        if (tabs.snapshot.tabs.size + trail.size > MAX_TABS) {
            showNotice(R.string.popup_capacity)
            return
        }
        val field = LineButtons.field(activity, resources.getString(R.string.line_group_name), trail.nameSuggestion.orEmpty())
        field.isSingleLine = true
        field.imeOptions = field.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val save = LineButtons.button(activity, resources.getString(R.string.line_trail_keep)) {
            val name = field.text.toString().trim().take(120).trimEnd()
            if (name.isBlank()) {
                field.requestFocus()
            } else if (current()) {
                navigationDialog?.dismiss()
                var edit: TabGroupEdit? = null
                if (change { edit = tabs.keepTrail(trail, name, nextLineGroupColour(tabs.snapshot.groups)) }) {
                    edit?.let { saved ->
                        note(resources.getString(R.string.line_tray_sort_added, saved.reused?.name ?: name),
                            resources.getString(R.string.library_undo)) {
                            if (!closed && !privateLocked && chromePreferences.lineLook) change { tabs.undoGrouping(saved) }
                        }
                    } ?: showNotice(R.string.popup_capacity)
                }
            }
        }
        showNavigationDialog(LineSheet(activity, resources.getString(R.string.line_group_prompt),
            LineRows.list(activity, listOf(field, save))))
    }

    fun showSiteInformation() {
        if (closed || privateLocked || pageListCoversPage || pictureInPicture) return
        val page = attached ?: return
        val address = page.displayAddress ?: return
        omnibox.dismiss()
        dismissMenuSurfaces()
        browserSettingsDialog?.dismiss()
        navigationDialog?.dismiss()
        siteInformationDialog?.dismiss()
        val site = page.siteInformation
        if (site != null) {
            lateinit var dialog: Dialog
            dialog = site.show(address, claudeSiteAccessHost.takeUnless { privateMode }) {
                if (siteInformationDialog === dialog) siteInformationDialog = null
            }
            siteInformationDialog = dialog
            return
        }
        val host = browserDisplayAddress(address)?.first ?: return
        val state = resources.getString(page.siteStatus)
        showNavigationDialog(V12AlertBuilder(activity)
            .setTitle(R.string.browser_site_info_title)
            .setMessage("$host\n$state")
            .setPositiveButton(android.R.string.ok, null)
            .create())
    }

    private fun showNavigationDialog(dialog: Dialog) {
        navigationDialog?.dismiss()
        navigationDialog = dialog
        dialog.setOnDismissListener { if (navigationDialog === dialog) navigationDialog = null }
        // Dialogs own their windows and do not inherit the Private Activity's capture protection.
        if (privateMode) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun addressButton(id: String, run: Boolean): Boolean {
        val page = attached ?: return false
        if (sideFocus != null || !chromePreferences.lineLook || !page.hasWebDocument || !PageStamp(page).isCurrent()) return false
        val context = page.menuContext(MenuTarget.PAGE)
        return if (run) activity.hasWindowFocus() && menuRegistry.perform(id, context)
            else menuRegistry.isAvailable(id, context)
    }

    private fun bookmarkPage() {
        val page = attached ?: return
        page.actionAddress?.let { historyControls?.saveBookmark(it, page.title) }
    }

    private fun registerLineServices() {
        menuRegistry.register(MenuTarget.LINK, MenuAction(
            MenuIds.OpenHere, MenuGroup.CONTEXT, resources.getString(R.string.line_open_here),
            visible = { chromePreferences.lineLook && it.linkUrl?.let(::webAddress) != null },
        ) { context -> context.linkUrl?.let { navigate(it, checkInitialAttachment = true) } }, privateAllowed = true)
        menuRegistry.register(MenuTarget.MEDIA, MenuAction(
            MenuIds.MediaFullscreen, MenuGroup.CONTEXT, resources.getString(R.string.line_media_full),
            visible = { chromePreferences.lineLook && it.mediaKind == MenuMediaKind.VIDEO && attached?.hasMenuTarget(it) == true },
        ) { context -> attached?.showFullscreenMedia(context) }, privateAllowed = true)

        fun bind(id: String, label: Int, available: (MenuContext) -> Boolean, run: (MenuContext) -> Unit) {
            menuRegistry.register(MenuTarget.PAGE, MenuAction(
                id, MenuGroup.THIS_PAGE, resources.getString(label),
                visible = { chromePreferences.lineLook && available(it) }, handler = run,
            ), privateAllowed = id == MenuIds.PutAside)
        }
        bind(MenuIds.PutAside, R.string.line_menu_put_aside, { services.putAside != null }) {
            services.putAside?.invoke()
        }
        bind(MenuIds.OpenFile, R.string.line_menu_open_file, { services.openFile != null }) {
            services.openFile?.invoke()
        }
        bind(MenuIds.TimeOnSites, R.string.line_menu_time_on_sites, { services.timeOnSites != null }) {
            services.timeOnSites?.invoke()
        }
        bind(MenuIds.ResearchPage, R.string.line_menu_research_page,
            { services.researchPage != null && it.url?.let(::webAddress) != null }) { context ->
            context.url?.let { services.researchPage?.invoke(it, context.title.orEmpty()) }
        }
        bind(MenuIds.Follow, R.string.line_menu_follow, { services.follow != null && it.url?.let(::webAddress) != null }) { context ->
            val address = context.url ?: return@bind
            val service = services.follow ?: return@bind
            if (!service.isFollowed(address)) service.follow(address, context.title.orEmpty())
            else {
                val stamp = PageStamp(attached ?: return@bind)
                val deadline = SystemClock.elapsedRealtime() + 10_000L
                var finished = false
                service.stop(address) { undo ->
                    if (!finished && SystemClock.elapsedRealtime() < deadline && stamp.isCurrent() &&
                        services.follow === service && undo != null
                    ) {
                        finished = true
                        note(resources.getString(R.string.line_menu_follow_finished),
                            resources.getString(R.string.line_menu_undo)) {
                            if (stamp.isCurrent() && services.follow === service) undo.undo()
                        }
                    }
                }
            }
        }
    }

    private fun registerMenuActions() {
        registerLineServices()
        if (privateMode) {
            menuHost.privateLine = { chromePreferences.lineLook }
            menuHost.privateCompanionCanAsk = ::canAskPrivateContext
            menuHost.privateCompanionAsk = { request ->
                if (request.context.target == MenuTarget.LINK) {
                    if (canAskPrivateContext(request.context)) askPrivateLink(request.context)
                } else if (canAskPrivateContext(request.context)) {
                    val selection = request.context.target == MenuTarget.SELECTION
                    stagePrivateContext(if (selection) PrivateCompanionEventKind.SELECTION else PrivateCompanionEventKind.ASK_PAGE,
                        if (selection) request.context.quote else null)
                }
            }
        }
        registerMenuAction(MenuIds.Forward) { page, _ ->
            page.move(back = false)
        }
        registerMenuAction(MenuIds.Bookmark, { _, context ->
            history != null && context.url?.let(::historyAddress) != null
        }) { page, context ->
            val displayedSaved = context.bookmarkSaved ?: return@registerMenuAction
            context.url?.let { applyBookmarkStar(page, it, context.title.orEmpty(), displayedSaved) }
        }
        registerMenuAction(MenuIds.DownloadPage, { _, context -> context.url != null }) { page, _ ->
            downloadPage(PageStamp(page))
        }
        registerMenuAction(MenuIds.SiteInformation, { page, _ ->
            page.siteInformation != null && page.displayAddress != null
        }) { _, _ -> showSiteInformation() }
        registerMenuAction(MenuIds.Reload, { page, _ -> page.canReload }) { page, _ ->
            if (page.failure != null || (chromePreferences.lineLook && page.isLoading)) reloadOrStop() else {
                page.invalidateMenuActions()
                hideFind()
                page.browser?.reload()
            }
        }
        registerMenuAction(MenuIds.NewTab, { _, _ ->
            if (!privateMode && chromePreferences.profileRoutingEnabled()) true else canOpenTab()
        }) { _, _ -> openNewTab() }
        registerMenuAction(MenuIds.NewPrivateTab, { _, _ ->
            if (!chromePreferences.profileRoutingEnabled()) !privateMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            else if (privateMode) (activity as? PrivateTabsActivity)?.canOpenPersonal() == true
            else canOpenTab()
        }) { _, _ ->
            if (!chromePreferences.profileRoutingEnabled()) PrivateTabsActivity.openNewTab(activity)
            else if (privateMode) (activity as? PrivateTabsActivity)?.openPersonal(BLANK)
            else openPersonalAddress(BLANK)
        }
        if (history != null) {
            menuHost.clearData = { openLibrary(LibraryPage.DELETE_BROWSING_DATA) }
            registerMenuAction(MenuIds.Bookmarks) { _, _ -> openLibrary(LibraryPage.BOOKMARKS) }
            registerMenuAction(MenuIds.History) { _, _ -> openLibrary(LibraryPage.HISTORY) }
            registerMenuAction(MenuIds.Downloads) { _, _ -> openLibrary(LibraryPage.DOWNLOADS) }
            registerMenuAction(MenuIds.ReadingList) { _, _ -> openLibrary(LibraryPage.READING_LIST) }
            registerMenuAction(MenuIds.AddToReadingList) { _, context ->
                context.linkUrl?.let { address -> addToReadingList(address, context.linkText.orEmpty().ifBlank { address }) }
            }
            menuRegistry.register(MenuTarget.PAGE, MenuAction(
                "library.add-current-page", MenuGroup.THIS_PAGE, resources.getString(R.string.library_add_to_reading_list),
                visible = { it.url != null },
            ) { addCurrentPageToReadingList() })
            menuRegistry.register(MenuTarget.PAGE, MenuAction(
                "library.save-offline", MenuGroup.THIS_PAGE, resources.getString(R.string.library_save_offline),
                visible = { it.url != null },
            ) { saveCurrentPageForOfflineReading() })
        }
        if (!privateMode) {
            registerMenuAction(MenuIds.DriveTasks, { _, _ ->
                chromePreferences.v12Look && enclosingDriveChrome()?.canOpenV12DriveTasks() == true
            }) { _, _ -> enclosingDriveChrome()?.openV12DriveTasks() }
            registerMenuAction(MenuIds.Settings) { _, _ -> showBrowserSettings() }
            registerMenuAction(MenuIds.RecentTabs) { _, _ ->
                switcher.showRecentlyClosed()
            }
        }
        registerMenuAction(MenuIds.FindInPage, { page, _ -> page.hasWebDocument }) { page, _ -> page.browser?.let(::showFind) }
        registerMenuAction(MenuIds.PagePictureInPicture, { page, _ ->
            page.hasWebDocument && fullscreen.supportsPictureInPicture
        }) { _, _ -> fullscreen.enterPictureInPicture() }
        registerMenuAction(MenuIds.DesktopSite, { page, _ -> page.hasWebDocument }) { page, _ ->
            page.invalidateMenuActions()
            hideFind()
            page.browser?.let { it.setDesktopSite(!it.desktopSite) }
        }
        answers?.let { panel ->
            if (chromePreferences.lineLook) panel.readPinCount()
            registerMenuAction(MenuIds.PinnedAnswers, { _, _ -> !chromePreferences.lineLook || panel.hasPins }) { _, _ ->
                panel.showPins()
            }
        }
        memories?.let { controls -> registerMenuAction(MenuIds.BrowsingMemories) { _, _ -> controls.open() } }

        if (chromePreferences.profileRoutingEnabled()) {
            ProfileLinkActions.register(this, this)
        } else {
            // B47's existing link/image routes remain intact until the embedding host opts in.
            registerMenuAction(MenuIds.OpenLinkNewTab, { _, _ -> canOpenTab() }) { _, context ->
                context.linkUrl?.let { openBackgroundTab(it) }
            }
            registerMenuAction(MenuIds.OpenLinkInGroup, { _, _ -> canOpenTab() && preferences.tabGroupsEnabled }) { page, context ->
                val url = context.linkUrl ?: return@registerMenuAction
                val stamp = PageStamp(page)
                switcher.chooseLinkGroup({ stamp.isCurrent() && canOpenTab() }) { group ->
                    if (stamp.isCurrent()) openBackgroundTab(url, group)
                }
            }
            registerMenuAction(MenuIds.OpenLinkPrivateTab, { _, _ ->
                if (privateMode) canOpenTab() else Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            }) { _, context ->
                context.linkUrl?.let { url ->
                    if (privateMode) openNewTab(url, checkInitialAttachment = true)
                    else PrivateTabsActivity.open(activity, url)
                }
            }
            registerMenuAction(MenuIds.OpenImageNewTab, { _, _ -> canOpenTab() }) { _, context ->
                context.imageUrl?.let { openNewTab(it, checkInitialAttachment = true) }
            }
        }
        registerMenuAction(MenuIds.CopyLink) { _, context -> context.linkUrl?.let(::copyText) }
        registerMenuAction(MenuIds.CopyLinkText) { _, context -> context.linkText?.let(::copyText) }
        registerMenuAction(MenuIds.ShareLink) { _, context -> context.linkUrl?.let(::share) }
        registerMenuAction(MenuIds.DownloadLink, { page, context ->
            page.hasMenuTarget(context) &&
            isDownloadable(context.linkUrl) && MenuMediaSource.fromUrl(context.linkUrl) != MenuMediaSource.STREAM
        }) { page, context ->
            context.linkUrl?.let { downloadResource(PageStamp(page), it) }
        }

        registerMenuAction(MenuIds.DownloadImage, { page, context -> page.hasMenuTarget(context) && isDownloadable(context.imageUrl) }) { page, context ->
            context.imageUrl?.let { downloadResource(PageStamp(page), it, image = true) }
        }
        registerMenuAction(MenuIds.CopyImage, { page, context -> page.hasMenuTarget(context) && isDownloadable(context.imageUrl) }) { page, context ->
            context.imageUrl?.let { transferImage(PageStamp(page), it, share = false) }
        }
        registerMenuAction(MenuIds.ShareImage, { page, context -> page.hasMenuTarget(context) && isDownloadable(context.imageUrl) }) { page, context ->
            context.imageUrl?.let { transferImage(PageStamp(page), it, share = true) }
        }
        registerMenuAction(MenuIds.SearchImage) { page, context ->
            context.imageUrl?.let { showImageSearch(PageStamp(page), it) }
        }

        registerMenuAction(MenuIds.MediaPictureInPicture, { page, context ->
            fullscreen.supportsPictureInPicture && context.mediaKind != null && page.hasMenuTarget(context)
        }) { page, context -> page.enterMediaPictureInPicture(context) }
        registerMenuAction(MenuIds.MediaSaveMoment, { page, context ->
            historyControls != null && context.url != null && page.mediaPositionFor(context) != null
        }) { page, context -> saveMediaMoment(page, context) }
        registerMenuAction(MenuIds.MediaCopyAddress) { _, context -> safeMenuUrl(context.mediaUrl)?.let(::copyText) }
        registerMenuAction(MenuIds.MediaLoop, { page, context -> page.canLoop(context) }) { page, context ->
            page.toggleLoop(context)
        }
        registerMenuAction(MenuIds.MediaShowControls, { page, context -> page.hasMediaTarget(context) }) { page, context ->
            if (chromePreferences.lineLook && !privateMode) page.showLinePlayback(context)
            else if (mediaControls?.context?.let { menuSameMediaElement(it, context) } == true) hideMediaControls()
            else showMediaControls(PageStamp(page), context)
        }

        registerMenuAction(MenuIds.SelectionCopy, { _, _ ->
            activeSelection?.isActionAvailable(SelectionActionDelegate.ACTION_COPY) == true
        }) { _, context ->
            if (privateMode) context.quote?.let(::copyText) else activeSelection?.copy()
        }
        registerMenuAction(MenuIds.SelectionSearch, { _, _ -> canOpenTab() }) { _, context ->
            context.quote?.trim()?.take(512)?.let { search ->
                chromePreferences.searchAddress(search)?.let { openNewTab(it) }
            }
        }
        registerMenuAction(MenuIds.SelectionShare) { _, context -> context.quote?.let(::share) }
        registerMenuAction(MenuIds.SelectionSelectAll, { _, _ ->
            activeSelection?.isActionAvailable(SelectionActionDelegate.ACTION_SELECT_ALL) == true
        }) { _, _ -> activeSelection?.selectAll() }

        pageTools.savePrintedPdf = { session, url, input ->
            val page = attached
            if (page == null || privateMode || !chromePreferences.lineLook || page.location != url ||
                page.session !== session || !PageStamp(page).isCurrent()) BrowserDownloads.discard(input)
            else offerPagePdf(PageStamp(page), url, input)
        }
        pageTools.readerChrome = chrome@{
            val page = attached ?: return@chrome null
            val stamp = PageStamp(page)
            if (!stamp.isCurrent()) return@chrome null
            org.lemma.browser.shell.pagetools.ReaderChrome(
                toolbar::readerBar,
                if (historyControls == null || privateMode || page.actionAddress?.let(::historyAddress) == null)
                    null else ::bookmarkPage,
            ) { action -> uiHandler.post { if (stamp.isCurrent()) action() } }
        }
        pageTools.desktop = desktop@{
            val page = attached ?: return@desktop null
            val stamp = PageStamp(page)
            val context = page.menuContext(MenuTarget.PAGE)
            if (!stamp.isCurrent() || !menuRegistry.isAvailable(MenuIds.DesktopSite, context)) return@desktop null
            (page.browser?.desktopSite == true) to {
                if (stamp.isCurrent()) menuRegistry.perform(MenuIds.DesktopSite, context)
                Unit
            }
        }
        pageTools.register { id, visible, action ->
            registerMenuAction(id, { page, _ -> page.hasWebDocument && visible() }) { _, _ -> action() }
        }
    }

    /** The running Drive chrome is the owner of its native task destination. */
    private fun enclosingDriveChrome(): DriveChrome? {
        var current: android.view.ViewParent? = parent
        while (current != null) {
            if (current is DriveChrome) return current
            current = current.parent
        }
        return null
    }

    private fun registerMenuAction(
        id: String,
        visible: (Page, MenuContext) -> Boolean = { _, _ -> true },
        action: (Page, MenuContext) -> Unit,
    ) {
        menuRegistry.register(id, { context -> attached?.let { visible(it, context) } == true }) { context ->
            attached?.let { action(it, context) }
        }
    }

    private fun canOpenTab() = tabs.snapshot.tabs.size + popups.size < MAX_TABS

    internal fun profileLinkAvailable(kind: TabProfileKind, inGroup: Boolean): Boolean {
        val opener = attached ?: return false
        if (!PageStamp(opener).isCurrent()) return false
        if (kind == opener.profile.kind) return canOpenTab() && (!inGroup || preferences.tabGroupsEnabled)
        if (inGroup) return false
        return if (kind == TabProfileKind.PRIVATE) Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            else (activity as? PrivateTabsActivity)?.canOpenPersonal() == true
    }

    override fun openLink(url: String, inGroup: Boolean, kind: TabProfileKind, source: OpenSource) {
        val opener = attached ?: return
        val stamp = PageStamp(opener)
        if (!stamp.isCurrent() || source !in setOf(OpenSource.LINK, OpenSource.OWNER_OVERRIDE)) return
        val target = webAddress(url)?.toASCIIString() ?: return
        val decision = ProfileRules.resolve(ProfileOpenRequest(source, opener.profile.ref, opener.profile.version,
            kind.takeIf { source == OpenSource.OWNER_OVERRIDE }), listOf(opener.profile))
        if (decision !is ProfileResolution.Open || decision.kind != kind) return
        if (kind == opener.profile.kind) {
            if (!canOpenTab()) return
            if (inGroup) {
                if (!preferences.tabGroupsEnabled) return
                switcher.chooseLinkGroup({ stamp.isCurrent() && canOpenTab() }) { group ->
                    if (stamp.isCurrent()) openBackgroundTab(target, group)
                }
            } else openBackgroundTab(target)
        } else if (!inGroup && source == OpenSource.OWNER_OVERRIDE) {
            if (kind == TabProfileKind.PRIVATE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                PrivateTabsActivity.open(activity, target, origin = TabTransferOrigin.child(opener.profile))
            } else if (kind == TabProfileKind.PERSONAL && privateMode) {
                (activity as? PrivateTabsActivity)?.openPersonal(target,
                    origin = TabTransferOrigin.child(opener.profile))
            }
        }
    }

    private fun openBackgroundTab(url: String, group: MenuTabGroup? = null) {
        if (!canOpenTab()) return
        change {
            val id = menuTabs.openBackground(url, group) ?: return@change
            activePages[id] = Page(id, url, checkInitialAttachment = true, profile = newProfile(attached?.profile))
                .apply { ownerOpenIdentity = siteActivity?.identity }
        }
    }

    private inner class PageStamp(val page: Page) {
        private val revision = page.documentRevision

        fun isCurrent(): Boolean = !closed && !activity.isFinishing && !activity.isDestroyed &&
            !privateLocked && !pageListCoversPage && !omnibox.isShowing && !pictureInPicture &&
            isAttachedToWindow && attached === page && revision == page.documentRevision
    }

    private fun openMenu() {
        val page = attached ?: return
        val stamp = PageStamp(page)
        if (!stamp.isCurrent()) return
        val context = page.menuContext(MenuTarget.PAGE)
        val sheet = showActions(stamp, context, MenuHeader(R.string.browser_menu_title)) ?: return
        val url = context.url?.let(::historyAddress) ?: return
        history?.isBookmarked(url) { result ->
            if (stamp.isCurrent() && menuSheet === sheet) {
                result.onSuccess(sheet::setBookmarked)
            }
        }
    }

    private fun openContextMenu(page: Page, element: ContextElement, screenX: Int, screenY: Int, wait: Boolean = true) {
        val stamp = PageStamp(page)
        if (!page.hasWebDocument || !stamp.isCurrent() || !activity.hasWindowFocus()) return
        val target = page.matchMenuTarget(element, screenX, screenY)
        if (target == null && wait) {
            val retry = Runnable {
                page.contextPending = null
                if (stamp.isCurrent()) openContextMenu(page, element, screenX, screenY, wait = false)
            }
            page.contextPending = {
                if (page.matchMenuTarget(element, screenX, screenY) != null) {
                    menuUi.removeCallbacks(retry)
                    retry.run()
                }
            }
            menuUi.postDelayed(retry, 1_500)
            return
        }
        page.claimMenuTarget(target)
        val link = safeMenuUrl(element.linkUri)
        val description = element.altText?.takeIf(String::isNotBlank) ?: element.title
        when (element.type) {
            ContextElement.TYPE_IMAGE -> {
                val context = page.menuContext(MenuTarget.IMAGE).copy(
                    linkUrl = link, imageUrl = safeMenuUrl(element.srcUri), targetToken = target?.token,
                )
                showActions(stamp, context, MenuHeader(R.string.browser_image_menu, description, context.imageUrl))
            }
            ContextElement.TYPE_AUDIO, ContextElement.TYPE_VIDEO -> {
                val audio = element.type == ContextElement.TYPE_AUDIO
                val source = element.srcUri?.takeIf { it.length <= MAX_MENU_URL_LENGTH }
                val context = page.menuContext(MenuTarget.MEDIA).copy(
                    mediaUrl = source,
                    mediaKind = if (audio) MenuMediaKind.AUDIO else MenuMediaKind.VIDEO,
                    targetToken = target?.token,
                    mediaElementId = target?.elementId,
                )
                val classified = context.copy(mediaSource = classifyMedia(context))
                if (mediaControls?.retarget(page, classified) == false) hideMediaControls()
                showActions(
                    stamp,
                    classified.copy(mediaPositionSeconds = page.mediaPositionFor(classified)),
                    MenuHeader(
                        if (audio) R.string.browser_audio_menu else R.string.browser_video_menu,
                        description, safeMenuUrl(source) ?: page.location,
                    ),
                )
            }
            else -> if (element.linkUri != null) {
                val context = page.menuContext(MenuTarget.LINK).copy(
                    linkUrl = link,
                    linkText = (target?.linkText ?: element.textContent)?.takeIf(String::isNotBlank),
                    targetToken = target?.token,
                )
                showActions(
                    stamp, context,
                    MenuHeader(R.string.browser_link_menu, context.linkText ?: description, link),
                )
            }
        }
    }

    private fun classifyMedia(context: MenuContext): MenuMediaSource {
        val native = attached?.targetFor(context)?.sourceKind
        if (native == MenuMediaSource.PROTECTED || native == MenuMediaSource.STREAM) return native
        return native ?: menuHost.classifyMedia?.invoke(context) ?: MenuMediaSource.fromUrl(context.mediaUrl)
    }

    private fun showActions(stamp: PageStamp, context: MenuContext, header: MenuHeader): BrowserMenuSheet? {
        val result = showSheet(header, stamp) ?: return null
        // B44 (#88): the wide Menu's Copy link tile copies the page address, as the link menu's Copy link does.
        if (context.target == MenuTarget.PAGE) {
            result.copyLink = context.url?.takeIf { it.isNotBlank() }?.let { address -> { copyText(address) } }
        }
        val actions = menuRegistry.actions(context).filterNot {
            chromePreferences.lineLook && it.id == MenuIds.OpenPageInMiniBrowser && barCovers.isNotEmpty()
        }
        if (chromePreferences.lineLook) {
            result.loading = stamp.page.isLoading
            result.siteInfo = resources.getString(stamp.page.siteStatus)
            result.following = !context.isPrivate && actions.any { it.id == MenuIds.Follow } &&
                context.url?.let { services.follow?.isFollowed(it) } == true
        }
        if (chromePreferences.v12Look && context.target == MenuTarget.IMAGE) {
            result.imageSearch = menuHost.defaultImageSearch to { provider ->
                // The inline options must pass the same registry visibility and page-owner checks as the chooser.
                if (menuSheet === result && stamp.isCurrent() && menuRegistry.isAvailable(MenuIds.SearchImage, context)) {
                    result.dismiss()
                    context.imageUrl?.let { searchImage(stamp, it, provider) }
                }
            }
        }
        val switchStates = mapOf(
            MenuIds.DesktopSite to (stamp.page.browser?.desktopSite == true),
            MenuIds.MediaLoop to stamp.page.isLooping(context),
            MenuIds.MediaShowControls to (mediaControls?.context?.let { menuSameMediaElement(it, context) } == true),
        )
        result.setActions(actions, switchStates, stamp.page.navigation.canMove(back = false)) { action ->
            if (menuSheet === result && stamp.isCurrent()) {
                if (action.id == MenuIds.Bookmark && result.bookmarkState.requestedValue() == null) return@setActions
                val decisionContext = context.copy(bookmarkSaved = result.bookmarkState.saved)
                result.dismiss()
                if (context.target == MenuTarget.MEDIA && context.targetToken != null) {
                    // Re-read the retained native element at decision time, including its DRM and current position.
                    stamp.page.inspectMenuTarget(context) { current ->
                        if (stamp.isCurrent() && current != null) menuRegistry.perform(action.id, current)
                    }
                } else if (stamp.isCurrent()) menuRegistry.perform(action.id, decisionContext)
            }
        }
        if (chromePreferences.lineLook && context.target == MenuTarget.IMAGE) {
            stamp.page.menuImageSize(context) { bytes ->
                if (menuSheet === result && stamp.isCurrent() && chromePreferences.lineLook) result.fileSize(bytes)
            }
        }
        return result
    }

    private fun showSheet(header: MenuHeader, stamp: PageStamp): BrowserMenuSheet? {
        if (!stamp.isCurrent()) return null
        dismissMenuSurfaces()
        val sheet = BrowserMenuSheet(activity, privateMode, header)
        sheet.onDismiss = { if (menuSheet === sheet) menuSheet = null }
        menuSheet = sheet
        if (!sheet.show()) {
            menuSheet = null
            return null
        }
        return sheet
    }

    private fun showSelection(page: Page, selection: Selection) {
        val stamp = PageStamp(page)
        if (!page.hasWebDocument || !stamp.isCurrent() || menuSheet != null || !activity.hasWindowFocus()) return
        removeSelectionToolbar()
        activeSelection = selection
        val context = page.menuContext(MenuTarget.SELECTION).copy(quote = selection.text)
        val actions = menuRegistry.actions(context, v12Look = chromePreferences.v12Look)
        if (actions.isEmpty()) {
            activeSelection = null
            return
        }
        val toolbar = HorizontalScrollView(activity).apply {
            id = R.id.browser_selection_toolbar
            isHorizontalScrollBarEnabled = false
            background = menuBackground(activity, R.color.browser_menu_surface, 18, border = true)
            elevation = menuDp(activity, 6).toFloat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                accessibilityPaneTitle = resources.getString(R.string.browser_selection_toolbar)
            }
        }
        val controls = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(menuDp(activity, 4), menuDp(activity, 4), menuDp(activity, 4), menuDp(activity, 4))
        }
        val perform = { action: MenuAction ->
            if (activeSelection === selection && stamp.isCurrent()) {
                val performed = menuRegistry.perform(action.id, context)
                if (performed && action.id != MenuIds.SelectionSelectAll && activeSelection === selection) {
                    // Private Ask reads the *live* Gecko selection asynchronously. Unselecting
                    // here races that read and silently discards the transient attachment.
                    // Remove the action bar, but leave Gecko's selection until the read settles.
                    val awaitingPrivateCapture = privateMode && action.id == MenuIds.SelectionAsk
                    val besideWords = !privateMode && chromePreferences.lineLook && action.id in
                        setOf(MenuIds.SelectionAsk, MenuIds.SelectionExplain, MenuIds.SelectionDefine)
                    removeSelectionToolbar(clear = !awaitingPrivateCapture && !besideWords)
                }
            }
        }
        actions.forEach { action -> controls.addView(menuButton(activity, action.label) { perform(action) }) }
        // B43: the v12 selection bar of frame v9-b08 when the v12 look is on; the same actions and order of work.
        toolbar.addView(toolbar.v12SelectionBar(actions, viewport.width - menuDp(activity, 16), perform) ?: controls)
        selectionToolbar = toolbar
        val spacing = menuDp(activity, 8)
        val width = (viewport.width - spacing * 2).coerceAtLeast(1)
        toolbar.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val viewportScreen = IntArray(2)
        viewport.getLocationOnScreen(viewportScreen)
        val top = selection.screenRect?.let { bounds ->
            val above = bounds.top.toInt() - viewportScreen[1] - toolbar.measuredHeight - spacing
            if (above >= spacing) above else bounds.bottom.toInt() - viewportScreen[1] + spacing
        } ?: spacing
        viewport.addView(toolbar, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            marginStart = spacing
            marginEnd = spacing
            topMargin = top.coerceIn(spacing, (viewport.height - toolbar.measuredHeight - spacing).coerceAtLeast(spacing))
        })
    }

    private fun removeSelectionToolbar(clear: Boolean = false) {
        val selection = activeSelection
        activeSelection = null
        selectionToolbar?.let(viewport::removeView)
        selectionToolbar = null
        if (clear && selection?.isActionAvailable(SelectionActionDelegate.ACTION_UNSELECT) == true) {
            selection.unselect()
        }
    }

    private fun dismissMenuSurfaces() {
        menuSheet?.dismiss()
        menuSheet = null
        removeSelectionToolbar(clear = true)
        bookmarkEdit?.dismiss()
        bookmarkEdit = null
        hideBookmarkSnackbar()
    }

    private fun saveMediaMoment(page: Page, context: MenuContext) {
        val sourcePage = context.url ?: return
        val position = page.mediaPositionFor(context)?.toLong() ?: return
        val timestamp = android.text.format.DateUtils.formatElapsedTime(position)
        val bookmarkUrl = sourcePage.substringBefore('#') + "#t=$position"
        val title = context.title.orEmpty().ifBlank { sourcePage }
        historyControls?.saveBookmark(bookmarkUrl, resources.getString(R.string.browser_media_bookmark, title, timestamp))
    }

    private fun showMediaControls(stamp: PageStamp, context: MenuContext) {
        hideMediaControls()
        val controls = MenuMediaControls(stamp, context)
        val inset = menuDp(activity, 8)
        viewport.addView(controls.view, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            marginStart = inset
            marginEnd = inset
            bottomMargin = inset
        })
        mediaControls = controls
        controls.refresh()
    }

    private fun hideMediaControls() {
        mediaControls?.let { viewport.removeView(it.view) }
        mediaControls = null
    }

    private inner class MenuMediaControls(private val stamp: PageStamp, initial: MenuContext) {
        var context = initial
            private set
        private val page get() = stamp.page
        private val play = menuButton(activity, resources.getString(R.string.browser_media_play)) {
            if (stamp.isCurrent()) page.toggleMediaPlayback(context)
        }
        private val rewind = menuButton(activity, resources.getString(R.string.browser_media_rewind)) { seek(-10.0) }
        private val advance = menuButton(activity, resources.getString(R.string.browser_media_advance)) { seek(10.0) }
        private val save = menuButton(activity, resources.getString(R.string.browser_media_save_options)) {
            if (stamp.isCurrent() && page.hasMediaTarget(context)) menuRegistry.perform(MenuIds.MediaSaveOptions, context)
        }.apply {
            contentDescription = text
            text = "⋯"
        }
        val view = HorizontalScrollView(activity).apply {
            id = R.id.browser_media_controls_panel
            background = menuBackground(activity, R.color.browser_menu_surface, 18, border = true)
            elevation = menuDp(activity, 6).toFloat()
            isHorizontalScrollBarEnabled = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                accessibilityPaneTitle = resources.getString(R.string.browser_media_controls)
            }
            addView(LinearLayout(activity).apply {
                addView(play)
                addView(rewind)
                addView(advance)
                addView(save)
                addView(menuButton(activity, resources.getString(R.string.browser_media_close_controls), ::hideMediaControls))
            })
            // B43: the v12 look draws these on the inverse card of the frames' snackbars, not on the lilac surface.
            if (chromePreferences.v12Look) {
                v12InverseCard()
                (getChildAt(0) as LinearLayout).let { row ->
                    for (i in 0 until row.childCount) (row.getChildAt(i) as? TextView)?.v12InverseCell(accent = i == 0)
                }
            }
        }

        fun refresh() {
            if (!stamp.isCurrent() || !page.hasMediaTarget(context)) {
                hideMediaControls()
                return
            }
            play.setText(if (page.isMediaPlaying(context)) R.string.browser_media_pause else R.string.browser_media_play)
            val seekable = page.canSeek(context)
            rewind.visibility = if (seekable) VISIBLE else GONE
            advance.visibility = if (seekable) VISIBLE else GONE
            save.visibility = if (menuRegistry.isAvailable(MenuIds.MediaSaveOptions, context)) VISIBLE else GONE
        }

        fun retarget(owner: Page, current: MenuContext): Boolean {
            if (stamp.page !== owner || !menuSameMediaElement(context, current)) return false
            context = current
            return true
        }

        private fun seek(delta: Double) {
            if (stamp.isCurrent()) page.seekMedia(context, delta)
        }
    }

    private fun applyBookmarkStar(page: Page, url: String, title: String, displayedSaved: Boolean) {
        val store = history ?: return
        val target = historyAddress(url) ?: return
        val stamp = PageStamp(page)
        store.applyBookmarkStar(target, title, displayedSaved) { result ->
            if (stamp.isCurrent()) result.fold(
                { saved -> if (saved != null) showBookmarkSnackbar(stamp, saved) else showNotice(R.string.browser_bookmark_removed) },
                { showNotice(R.string.history_unavailable) },
            )
        }
    }

    private fun showBookmarkSnackbar(stamp: PageStamp, saved: Bookmark) {
        hideBookmarkSnackbar()
        if (chromePreferences.lineLook) {
            note(resources.getText(R.string.line_starred), resources.getText(R.string.line_change_star)) {
                if (stamp.isCurrent()) editBookmark(stamp, saved)
            }
            return
        }
        val snackbar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = menuBackground(activity, R.color.browser_menu_surface, 16, border = true)
            elevation = menuDp(activity, 6).toFloat()
            setPadding(menuDp(activity, 16), menuDp(activity, 4), menuDp(activity, 4), menuDp(activity, 4))
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            addView(menuText(activity, resources.getString(R.string.browser_bookmark_saved), 16), LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menuButton(activity, resources.getString(R.string.browser_bookmark_edit)) {
                hideBookmarkSnackbar()
                if (stamp.isCurrent()) editBookmark(stamp, saved)
            })
            // B43: the frames' snackbar: the inverse card, its ink and the accent action.
            if (chromePreferences.v12Look) {
                v12InverseCard()
                (getChildAt(0) as? TextView)?.let { message ->
                    val colors = V12SelectionBar.colors(V12Sheet.night(activity))
                    message.setTextColor(colors.text)
                    message.textSize = V12SelectionBar.TEXT_SP
                }
                (getChildAt(1) as? TextView)?.v12InverseCell(accent = true)
            }
        }
        val inset = menuDp(activity, 12)
        viewport.addView(snackbar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            marginStart = inset
            marginEnd = inset
            bottomMargin = inset
        })
        bookmarkSnackbar = snackbar
        val timeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                ?.getRecommendedTimeoutMillis(6000, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS or
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT) ?: 6000
        } else 6000
        snackbar.postDelayed({ if (bookmarkSnackbar === snackbar) hideBookmarkSnackbar() }, timeout.toLong())
    }

    private fun hideBookmarkSnackbar() {
        bookmarkSnackbar?.let(viewport::removeView)
        bookmarkSnackbar = null
    }

    private fun editBookmark(stamp: PageStamp, saved: Bookmark) {
        val store = history ?: return
        val editor = EditText(activity).apply {
            setText(saved.title.take(512))
            setHint(R.string.browser_bookmark_title)
            setSingleLine()
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        }
        val dialog = V12AlertBuilder(activity)
            .setTitle(R.string.browser_edit_bookmark)
            .setView(editor)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                if (stamp.isCurrent()) {
                    val newTitle = editor.text.toString().trim().take(512)
                    store.query({ renameSavedBookmark(saved, newTitle) }) { result ->
                        if (stamp.isCurrent()) {
                            result.onSuccess { updated -> if (!updated) showNotice(R.string.browser_bookmark_gone) }
                                .onFailure { showNotice(R.string.history_unavailable) }
                        }
                    }
                }
            }.create()
        bookmarkEdit = dialog
        dialog.setOnDismissListener { if (bookmarkEdit === dialog) bookmarkEdit = null }
        dialog.show()
    }

    private fun downloadPage(stamp: PageStamp) {
        val session = stamp.page.session ?: return
        val url = stamp.page.location ?: return
        if (!stamp.isCurrent()) return
        session.saveAsPdf().accept({ input ->
            activity.runOnUiThread {
                if (input != null && stamp.isCurrent()) {
                    offerPagePdf(stamp, url, input)
                } else BrowserDownloads.discard(input)
            }
        }, {
            activity.runOnUiThread { if (stamp.isCurrent()) showNotice(R.string.browser_download_failed) }
        })
    }

    private fun offerPagePdf(stamp: PageStamp, url: String, input: InputStream) {
        offerMenuDownload(stamp, WebResponse.Builder(url)
            .header("Content-Type", "application/pdf")
            .header("Content-Disposition", "attachment; filename=page.pdf")
            .body(input).build())
    }

    private fun downloadResource(stamp: PageStamp, url: String, image: Boolean = false) {
        stamp.page.fetchSelectedResource(stamp, url, image) { response ->
            if (response != null && stamp.isCurrent()) offerMenuDownload(stamp, response)
            else {
                BrowserDownloads.discard(response?.body)
                if (stamp.isCurrent()) showNotice(R.string.browser_download_failed)
            }
        }
    }

    private fun offerMenuDownload(stamp: PageStamp, response: WebResponse) {
        awaitMenuOwnerFocus(stamp, { stamp.page.features.download(response) }, { BrowserDownloads.discard(response.body) })
    }

    private fun awaitMenuOwnerFocus(stamp: PageStamp, accepted: () -> Unit, cancelled: () -> Unit) {
        // Dialog dismissal returns window focus asynchronously. Keep ownership tied to this exact
        // document while awaiting that handoff; an offscreen or expired request closes its stream.
        val decision = MenuFocusHandoff(SystemClock.elapsedRealtime() + 1_000, accepted, cancelled)
        val attempt = object : Runnable {
            override fun run() {
                if (!decision.advance(stamp.isCurrent(), activity.hasWindowFocus(), SystemClock.elapsedRealtime())) {
                    menuUi.postDelayed(this, 16)
                }
            }
        }
        attempt.run()
    }

    private fun isDownloadable(url: String?): Boolean =
        url != null && (!privateMode || webAddress(url)?.scheme.equals("https", ignoreCase = true))

    private fun transferImage(stamp: PageStamp, url: String, share: Boolean) {
        stamp.page.fetchSelectedResource(stamp, url, image = true, raster = true) { response ->
            if (response == null) {
                if (stamp.isCurrent()) showNotice(R.string.browser_image_unavailable)
                return@fetchSelectedResource
            }
            menuIo.execute {
            val app = activity.applicationContext
            val file = runCatching { stageMenuImage(app, response) }.getOrNull()
            activity.runOnUiThread {
                if (!stamp.isCurrent()) {
                    file?.let(::deleteMenuImage)
                } else if (file == null) {
                    showNotice(R.string.browser_image_unavailable)
                } else {
                    if (privateMode) privateMenuImages.add(file)
                    awaitMenuOwnerFocus(stamp, accepted = {
                    val uri = CameraCaptureProvider.uri(app, file)
                    val label = resources.getString(R.string.browser_image_menu)
                    val clip = ClipData.newUri(activity.contentResolver, label, uri)
                    if (share) {
                        shareIntent(Intent(Intent.ACTION_SEND).setType("image/jpeg")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .apply { clipData = clip })
                    } else {
                        copyClip(clip)
                    }
                    menuUi.postDelayed({
                        privateMenuImages.remove(file)
                        deleteMenuImage(file)
                    }, if (privateMode) 300_000L else 3_600_000L)
                    }, cancelled = {
                        privateMenuImages.remove(file)
                        deleteMenuImage(file)
                    })
                }
            }
            }
        }
    }

    private fun showImageSearch(stamp: PageStamp, image: String) {
        val sheet = showSheet(MenuHeader(R.string.browser_search_image), stamp) ?: return
        MenuImageSearchProvider.ordered(menuHost.defaultImageSearch).forEach { provider ->
            sheet.addButton(provider.label) {
                sheet.dismiss()
                if (stamp.isCurrent()) searchImage(stamp, image, provider)
            }
        }
    }

    private fun searchImage(stamp: PageStamp, image: String, provider: MenuImageSearchProvider) {
        val source = webAddress(image)
        if (source == null || !canOpenTab() || !isPublicImageAddress(source)) {
            showNotice(R.string.browser_image_search_unavailable)
            return
        }
        stamp.page.isPublicMenuImage(image) { publicImage ->
            if (!stamp.isCurrent()) return@isPublicMenuImage
            if (publicImage) awaitMenuOwnerFocus(stamp, { openNewTab(imageSearchUrl(provider, image)) }, {})
            else showNotice(R.string.browser_image_search_unavailable)
        }
    }

    private fun copyText(text: String) {
        copyClip(ClipData.newPlainText(resources.getString(R.string.browser_clipboard_label), text.take(65_536)))
    }

    private fun copyClip(clip: ClipData) {
        if (privateMode) {
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        try {
            activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        } catch (_: SecurityException) {
            showNotice(R.string.browser_clipboard_unavailable)
        }
    }

    private fun currentLibraryPage(): Pair<String, String>? {
        if (privateMode || closed || pageListCoversPage) return null
        val page = attached ?: return null
        return (page.actionAddress ?: return null) to page.title
    }

    private fun personalBrowsingStorageAvailable(): Boolean {
        if (privateMode || closed) return false
        if ((activePages.values + popups).any { (it.browser?.view as? GeckoView)?.session?.isOpen == true }) return true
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
        return (listOfNotNull(attached) + activePages.values + popups).asSequence()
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
                activePages[replacement.id] = Page(replacement.id)
            }
            syncViews()
        }
        return removing.size
    }

    private fun generateCurrentPdf(address: String, finished: (Result<InputStream>) -> Unit) {
        val normalized = webAddress(address)?.toASCIIString()
        val active = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        val page = (listOfNotNull(attached) + activePages.values).firstOrNull {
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

    private fun share(text: String) {
        shareIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.take(65_536)))
    }

    private fun shareIntent(send: Intent) {
        try {
            activity.startActivity(Intent.createChooser(send, null))
        } catch (_: ActivityNotFoundException) {
            showNotice(R.string.share_unavailable)
        } catch (_: SecurityException) {
            showNotice(R.string.share_unavailable)
        }
    }

    private fun showFind(browser: BrowserPage) {
        hideFind()
        omnibox.dismiss()
        val bar = FindBar(activity, browser, ::hideFind)
        findBar = bar
        findSlot.addView(bar)
        if (chromePreferences.lineLook) updateToolbar()
        bar.focusQuery()
    }

    private fun hideFind() {
        val wasShowing = findBar != null
        findBar?.close()
        findBar = null
        findSlot.removeAllViews()
        if (wasShowing && !closed && chromePreferences.lineLook) updateToolbar()
    }

    private fun openPopup(opener: Page, openerVersion: Int, location: String, create: (BrowserPage.Events) -> BrowserPage): BrowserPage? {
        if (closed || privateLocked || tabs.switchPending || pageListCoversPage || !activity.hasWindowFocus()) return null
        val profilesEnabled = chromePreferences.profileRoutingEnabled()
        if (!profilesEnabled && attached !== opener) return null
        if (opener.released || opener.switchingProfile) {
            if (profilesEnabled) showNotice(R.string.b49_popup_blocked)
            return null
        }
        val live = (activePages.values.filter { it.tabId in tabs.snapshot.tabs.map(ManualTab::id) } + popups)
            .filterNot { it.released }.map { it.profile }
        val decision = ProfileRules.resolve(ProfileOpenRequest(OpenSource.POPUP, opener.profile.ref, openerVersion), live)
        if (decision !is ProfileResolution.Open || opener.navigation.atNativeHome || opener.failure != null) {
            if (profilesEnabled) showNotice(R.string.b49_popup_blocked)
            return null
        }
        if (location.isNotEmpty() && location != BLANK && webAddress(location) == null) return null
        if (tabs.snapshot.tabs.size + popups.size >= MAX_TABS) {
            showNotice(R.string.popup_capacity)
            return null
        }
        val popup = Page(
            profile = newProfile(opener.profile),
            openedBlankPopup = location.isEmpty() || location == BLANK,
        )
        val child = try {
            create(popup)
        } catch (_: IllegalStateException) {
            closePage(popup)
            showNotice(R.string.tab_open_failed)
            return null
        }
        popup.bind(child, location)
        popups.add(popup)
        showPage(popup)
        return child
    }

    /** A new tab replaces the pop-ups, except when one of them holds work that closing it would lose. */
    private fun retirePopups(): Boolean {
        if (popups.any(Page::hasPendingWork)) return false
        popups.firstOrNull()?.let(::dismissPopup)
        return true
    }

    private fun dismissPopup(popup: Page) {
        val index = popups.indexOf(popup)
        if (index < 0) return
        while (popups.size > index) closePage(popups.removeAt(popups.lastIndex))
        if (!closed && !privateLocked) syncViews()
    }

    private fun closePage(page: Page) {
        page.lineClosed()
        page.tabId?.let { siteActivity?.tracker?.closeTab(it) }
        if (attached === page) {
            detachPage()
        }
        page.release()
        page.features.close()
        if (privateMode) onSystemOwnerInvalidated(page.features)
        page.closeBrowser()
    }

    /**
     * Leaves the browser for whatever was there before it. A host calls this where it would close its browser window:
     * while a Private window belongs to the same task, the whole browser steps back, so that closing one window never
     * uncovers the other.
     */
    fun leaveBrowser() {
        if (privateMode) leavePrivate()
        else if (!activity.isFinishing && !(windowPair?.otherMayBeOpen == true && activity.moveTaskToBack(true))) activity.finish()
    }

    /** B60: a host forwards this from its browser activity, so that Private locks beside another app as it always has. */
    fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        windowPair?.setTopResumed(isTopResumedActivity)
    }

    /** The other half of the browser. One window brings its live peer forward, with the same screen where it can. */
    private fun switchWindow(list: Boolean) {
        if (showOther(ShowRequest(list = list))) return
        if (privateMode) leavePrivate() else openPrivate?.invoke()
    }

    private fun showOther(request: ShowRequest): Boolean =
        if (privateMode) (activity as? PrivateTabsActivity)?.showPersonal(request) == true
        else PrivateTabsActivity.show(activity, request)

    /** The other window asked for one of these tabs, or for the list. The tab may have closed meanwhile. */
    internal fun showShared(request: ShowRequest): Boolean {
        if (closed || privateLocked || tabs.switchPending) return false
        val id = request.tab?.let { key ->
            tabs.snapshot.tabs.firstOrNull { profileForTab(it.id).run { ref == key.ref && version == key.version } }?.id
        }
        if (id != null && popups.isEmpty()) {
            vacantPrivateId = null
            if (selectFullTab(id, touchIfSelected = true)) {
                libraryTabTimes?.noteUse(id)
                closeSwitcher()
                return true
            }
        }
        if (request.list || request.tab != null) openTabSwitcher()
        return true
    }

    /**
     * B60: what the other window's list may show of these tabs. A copy for one live message: it never enters
     * [tabs], which Drive, Companion, suggestions, history and sync read.
     */
    internal fun sharedTabs(locked: Boolean, titles: Boolean): SharedTabs {
        if (closed) return SharedTabs(locked, emptyList(), emptyList())
        val open = tabs.snapshot.tabs.associateBy { tab -> profileForTab(tab.id).let { SharedTabKey(it.ref, it.version) } }
        return SharedTabs.of(open.keys.toList(), locked, titles, windowPair?.others?.lastOrder.orEmpty()) { key ->
            val tab = open.getValue(key)
            val page = activePages[tab.id]
            val blank = page?.navigation?.atNativeHome
                ?: (tab.address == null || tab.address == NATIVE_NEW_TAB_ADDRESS || tab.address == BLANK_TAB_ADDRESS)
            if (blank) newTabTitle()
            else shownTitle((page?.let(::pageTitle) ?: tab.title)
                .takeUnless { it == resources.getString(R.string.tab_loading) }, page?.location ?: tab.address)
        }
    }

    /** B60: the other window's list closed one of these tabs. A locked tab can be closed too, and offers no Undo. */
    internal fun closeShared(key: SharedTabKey) {
        if (closed || tabs.switchPending) return
        val id = tabs.snapshot.tabs.firstOrNull { profileForTab(it.id).run { ref == key.ref && version == key.version } }?.id ?: return
        if (!privateLocked) change { tabs.closeTabs(listOf(id)) } else {
            tabs.closeTabs(listOf(id))
            prunePages()
            windowPair?.ownTabsChanged()
        }
        if (privateMode && tabs.snapshot.tabs.isEmpty()) activity.finish()
    }

    /** B60: closing Private tabs is final in the shared list. With the last one, the Personal list comes forward. */
    private fun closePrivate(ids: List<String>) {
        if (!change { tabs.closeTabs(ids) } || tabs.snapshot.tabs.isNotEmpty()) return
        if (windowPair != null) switchWindow(list = true)
        activity.finish()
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
        if (hide && (privateLocked || pageListCoversPage || omnibox.isShowing || fullscreenPage != null)) return
        if (autoHidden == hide) return
        autoHidden = hide
        if (fullscreenPage == null && !pictureInPicture) toolbar.updateCollapse(hide, animate)
        updateToolbar()
    }

    private fun lineGroup(): LineGroupBar.Group? {
        if (!chromePreferences.lineLook || !preferences.tabGroupsEnabled || popups.isNotEmpty()) return null
        val snapshot = tabs.snapshot
        val active = snapshot.tabs.firstOrNull { it.id == snapshot.selected && !it.pinned } ?: return null
        val group = snapshot.groups.firstOrNull { it.id == active.groupId } ?: return null
        val entries = snapshot.tabs.filter { !it.pinned && it.groupId == group.id }.map {
            LineGroupBar.Entry(it.id, it.title.ifBlank { it.host ?: resources.getString(R.string.line_add_page) })
        }
        return LineGroupBar.Group(group.name, LineTiles.Group.stored(group.colour.name), entries, active.id,
            select = { id -> if (tabs.snapshot.tabs.any { it.id == id && it.groupId == group.id }) selectFullTab(id) },
            open = ::openTabSwitcher,
            add = if (!canOpenTab()) null else ({
                if (tabs.snapshot.groups.any { it.id == group.id }) change {
                    tabs.open(nativeHome = true)
                    tabs.snapshot.selected?.let { tabs.addToGroup(listOf(it), group.id) }
                }
            }),
        )
    }

    private fun updateToolbar() {
        val page = attached
        lineEvents.display(this.page)
        val profilesEnabled = chromePreferences.profileRoutingEnabled()
        if (boundProfileSwitch !== page || boundProfileFlag != profilesEnabled) {
            boundProfileSwitch = page
            boundProfileFlag = profilesEnabled
            toolbar.setProfileSwitch(page.takeIf { profilesEnabled }) {
                attached?.takeUnless { it.released || it.switchingProfile || closed || privateLocked || pageListCoversPage }
                    ?.profile?.let { "${it.ref}:${it.version}" }
            }
            toolbar.place(effectiveAddressPosition(), chromePreferences.toolbarShortcut, wide, tabStrip,
                v12 = chromePreferences.v12Look, line = chromePreferences.lineLook)
        }
        val opener = page?.takeIf { profilesEnabled && it.tabId == null && it.showPopupOrigin }?.profile?.openerRef
        popupOrigin.visibility = if (opener != null && fullscreenPage == null && !pictureInPicture) VISIBLE else GONE
        if (opener != null && page != null) {
            val number = opener.removePrefix("tab-")
            val palette = if (privateMode) org.lemma.browser.shell.chrome.V12Tokens.privatePalette(activity)
                else org.lemma.browser.shell.chrome.V12Tokens.palette(activity)
            popupOrigin.setTextColor(if (privateMode) palette.accentInk else palette.success)
            popupOrigin.text = resources.getString(R.string.b49_popup_origin, number, number)
            popupOrigin.setOnClickListener {
                if (attached === page && page.showPopupOrigin) {
                    val owner = activePages.values.firstOrNull { it.profile.ref == opener && !it.released }
                    dismissPopup(page)
                    owner?.tabId?.let { selectFullTab(it) }
                }
            }
        } else if (popupOrigin.hasOnClickListeners()) {
            popupOrigin.setOnClickListener(null)
        }
        val secondary = sideFocus?.takeIf { sideId != null && chromePreferences.lineLook }
        val other = secondary?.page
        val address = if (other == null) page?.actionAddress else other.address.takeIf { webAddress(it) != null }
        val loading = other?.loading ?: (page?.isLoading == true)
        updateSidebar()
        toolbar.render(
            ToolbarState(
                address = other?.address ?: page?.displayAddress,
                searchTerms = (other?.address ?: page?.displayAddress)?.let(chromePreferences::searchTerms),
                canSplit = sideButton, splitActive = sideId != null, secondary = other != null,
                siteStatus = page?.siteStatus ?: R.string.browser_site_info_title,
                offline = page?.failure?.type == BrowserError.OFFLINE,
                group = lineGroup(),
                firstPage = other == null && page?.navigation?.atNativeHome == true && isFirstPage(),
                newPage = other == null && page?.navigation?.atNativeHome == true,
                backHistory = if (other == null) page?.navigation?.canMove(back = true) == true else other.canGoBack == true,
                forward = secondary?.forward ?: (page?.navigation?.canMove(back = false) == true),
                tabCount = countedPages(),
                popup = popups.isNotEmpty(),
                trayOpen = switcherOpen,
                capacity = tabs.snapshot.tabs.size + popups.size < MAX_TABS,
                canBookmark = address != null && historyControls != null,
                canShare = address != null,
                canReload = page?.canReload == true,
                loading = loading,
                progress = page?.loadProgress ?: 0,
                title = org.lemma.browser.shell.chrome.v12FocusTitle(page?.failure?.let { resources.getString(it.type.title) }, page?.title), failed = page?.failure != null,
            ),
        )
        val showChrome = fullscreenPage == null && !pictureInPicture
        revealToolbar.visibility = if (showChrome && autoHidden) VISIBLE else GONE
        if (chromePreferences.lineLook) {
            toolbar.topAvailable = showChrome && !privateLocked
            toolbar.covered = barCovers.isNotEmpty() || findBar != null || omnibox.isShowing || pageListCoversPage || !showChrome || privateLocked
            toolbar.waiting(page?.waitingForSite == true)
        }
        slowLoad.visibility = if (!chromePreferences.lineLook && showChrome && page?.isSlow == true) VISIBLE else GONE
        syncPageTools()
        syncPrivateCompanion()
    }

    private fun syncPageTools() {
        val page = attached?.takeUnless {
            closed || !isAttachedToWindow || privateLocked || pageListCoversPage || omnibox.isShowing ||
                fullscreenPage != null || pictureInPicture || it.navigation.atNativeHome || it.failure != null
        }
        if (page == null || autoHidden) pageTools.setChromeVisible(false)
        pageTools.select(page?.tools)
        if (page != null && !autoHidden) pageTools.setChromeVisible(true)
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
        windowPair?.ownTabsChanged()
    }

    private fun showNotice(message: Int) {
        if (closed || privateLocked) return
        if (chromePreferences.lineLook) return note(resources.getText(message))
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
        readingWindow?.close()
        connection?.close()
        connection = null
        stopRestoreTracking()
        sideWindow?.bindSideBySide(null)
        canShowPersonalPreview = null
        taskListener?.close()
        taskListener = null
        currentTask = null
        putAwayPictures.evictAll()
        onLeavePersonal = null
        if (privateMode) windowPair?.others?.viewer = null else windowPair?.close()
        siteActivity?.close()
        siteActivity = null
        if (privateMode) retirePrivateCompanion()
        switchMetadata.clear()
        val recovery = tabs.snapshot.switchRecovery
        if (recovery != null) store?.leaveSwitch(recovery.admissionId)
        else heldSwitchId?.let { PendingAdmission.find(it)?.releasePage() }
        heldSwitchId = null
        if (tabs.switchPending) rememberMetadata { tabs.cancelSwitchHome() }
        heldForSwitch?.let(::closePage)
        heldForSwitch = null
        pageTools.close()
        navigationRules.close()
        privateMenuImages.forEach(::deleteMenuImage)
        privateMenuImages.clear()
        preferenceObserver?.close()
        preferenceObserver = null
        backRegistration?.close()
        backRegistration = null
        navigationDialog?.dismiss()
        browserSettingsDialog?.dismiss()
        siteInformationDialog?.dismiss()
        downloadSettings?.close()
        omnibox.close()
        library?.close()
        library = null
        downloadReader = null
        historyControls?.close()
        memories?.close()
        answers?.close()
        ask?.hide()
        dismissMenuSurfaces()
        switcher.hide()
        uiHandler.removeCallbacksAndMessages(null)
        faviconCache.close()
        undoWindow.clear()
        leaveFullscreen()
        hideFind()
        popups.asReversed().forEach(::closePage)
        popups.clear()
        activePages.values.forEach(::closePage)
        activePages.clear()
        lineEvents.clear()
        barCovers.clear()
        trailOpener.clear()
        privateContexts?.stop()
        tabProfiles.clear()
        miniTabs = null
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
        private var checkInitialAttachment: Boolean = false,
        profile: TabProfile = tabId?.let(::profileForTab) ?: newProfile(),
        private val openedBlankPopup: Boolean = false,
        private val identitySaved: Boolean = false,
    ) : BrowserPage.Events, ProfileSwitchHost {
        val profile = profile
        private val createdProfileVersion = profile.version
        var ownerOpenIdentity: Any? = null

        fun attendedTab(): String? = tabId?.takeIf {
            profile.kind == TabProfileKind.PERSONAL && !switchingProfile && ownsVisiblePage() &&
                tabs.snapshot.selected == it
        }
        var switchingProfile = false
            private set
        private var beforeUnloadPending = false
        private var formEdited = false
        init {
            if (tabId != null) {
                if (!identitySaved) personalProfileRecords?.remember(tabId, profile)
                tabProfiles[tabId] = profile
            }
            privateContexts?.retain(profile.context)
        }
        var showPopupOrigin = tabId == null && profile.openerRef != null
        private var rootReleased = false
        private var closingSessions = 0
        private fun releaseRootIfClosed() {
            if (privateContexts != null && released && browser == null && closingSessions == 0 && !rootReleased) {
                rootReleased = true
                privateContexts.release(profile.context)
            }
        }
        val features = ManualPageFeatures(
            activity, privateMode,
            sourceSession = downloadOwner.let { owner -> { address -> owner.get()?.downloadContext(address) } },
            navigationRules = navigationRules,
        ) {
            !closed && !privateLocked && !pageListCoversPage && attached === this && !navigation.atNativeHome && failure == null
        }
        init {
            features.prompts.currentSite = { displayAddress?.let(::webAddress)?.host }
            features.prompts.fileLimit = { reply -> tools?.source?.fileLimit(reply) ?: reply(null) }
        }
        private val media = TabMediaDelegate(features.media) { engine ->
            if (!privateMode) MediaPlaybackService.clear(engine)
        }
        override val promptDelegate: GeckoSession.PromptDelegate by lazy {
            menuDelegate(GeckoSession.PromptDelegate::class.java, features.prompts,
                object : GeckoSession.PromptDelegate {
                    override fun onBeforeUnloadPrompt(session: GeckoSession,
                        prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                        beforeUnloadPending = true
                        return features.prompts.onBeforeUnloadPrompt(session, prompt)
                    }
                })
        }

        override fun currentProfile(): TabProfileKind = profile.kind

        override fun hasPendingWork(): Boolean {
            // The isolated content actor reports only that a trusted edit happened, not
            // the field/value. A clean loaded document must switch without an extra dialog.
            val companion = (parent as? CompanionBrowser).takeUnless { privateMode }
            val decisionPending = if (companion != null && tabId != null)
                companion.hasPendingDecision(tabId) != false else false
            return beforeUnloadPending || formEdited || decisionPending
        }

        override fun switchProfile() {
            if (closed || released || switchingProfile || tabs.switchPending || privateLocked || pageListCoversPage ||
                attached !== this || activity.isFinishing || activity.isDestroyed) return
            switchingProfile = true
            val attempt = SwitchAttempt(profile, navigationRevision, displayAddress)
            var decided = false
            fun reject(): SwitchSettlement? {
                switchingProfile = false
                updateToolbar()
                showNotice(R.string.tab_open_failed)
                return null
            }
            fun complete(admission: SwitchAdmission?): SwitchSettlement? {
                if (decided || closed || released || !switchingProfile) return null
                decided = true
                if (admission == null || activity.isFinishing || activity.isDestroyed ||
                    !attempt.current(profile, navigationRevision, displayAddress)) return reject()
                if (tabId == null) {
                    // The selected popup is the last one. Do not retire any child opened later.
                    if (popups.lastOrNull() !== this) return reject()
                } else if (activePages[tabId] !== this) return reject()
                try {
                    if (!tabs.holdForSwitch(tabId, admission, profile)) return reject()
                } catch (_: IOException) {
                    return reject()
                }
                // Hold the actual live page, never a reconstructed copy of its old document.
                // Nothing else can claim its ref or mutate the tray before the decision.
                heldForSwitch = this
                heldSwitchId = admission.id
                if (attached === this) detachPage()
                if (tabId == null) popups.removeAt(popups.lastIndex) else {
                    activePages.remove(tabId)
                    tabProfiles.remove(tabId)
                }
                return settle@{ published ->
                    if (closed || heldForSwitch !== this) return@settle
                    heldForSwitch = null
                    heldSwitchId = null
                    rememberMetadata { tabs.settleHeldSwitch(published) }
                    if (published) {
                        if (!privateMode && tabId != null) (parent as? CompanionBrowser)?.cancelPendingDecision(tabId)
                        closePage(this)
                    } else {
                        switchingProfile = false
                        if (tabId == null) popups.add(this) else {
                            activePages[tabId] = this
                            tabProfiles[tabId] = profile
                        }
                        showNotice(R.string.tab_open_failed)
                    }
                    flushSwitchMetadata()
                    if (privateMode && privateLocked) prunePages() else syncViews()
                    if (privateMode && tabs.snapshot.tabs.isEmpty()) activity.finish()
                }
            }
            val origin = attempt.origin
            val launched = if (privateMode) (activity as? PrivateTabsActivity)?.openPersonal(BLANK, ::complete, origin) == true
                else PrivateTabsActivity.open(activity, BLANK, ::complete, origin)
            if (!launched) complete(null)
            else updateToolbar()
        }
        override val permissionDelegate get() = features.permissions
        override val mediaSessionDelegate get() = media
        val navigation = NavigationState().apply {
            hasNativeHome = initialAddress == null && tabId != null
            atNativeHome = hasNativeHome
        }
        val scroll = ChromeScroll(dp(16))
        var browser: BrowserPage? = null
            private set
        var tools: PageTools.Document? = null
            private set
        private var gecko: GeckoChromeSession? = null
        var siteInformation: GeckoSiteInformation? = null
            private set
        private var browserSettings: GeckoBrowserSettings? = null
        private var loadAfterBind = false
        private var documentGeneration = 0L
        private var pdfOfferedGeneration = -1L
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
        var security: SecurityInformation? = null
            private set
        private var loadStarted: Long? = null
        var loadProgress = 0
            private set
        val offlineWait = OfflineRecovery()
        var failure: BrowserFailure? = null
            private set
        private var failureRetainsPage = false
        private val slowNotice = Runnable { if (attached === this) updateToolbar() }
        private var firstContent = false
        private var notifiedClosed = false
        fun lineClosed() {
            if (notifiedClosed || !chromePreferences.lineLook) return
            notifiedClosed = true
            reference()?.let(lineEvents::closed)
        }
        val waitingForSite get() = !firstContent && loadStarted?.let {
            isLoading && SystemClock.elapsedRealtime() - it >= LINE_WAIT_MS
        } == true

        val displayAddress: String?
            get() = failure?.address ?: if (navigation.atNativeHome) null else pendingAddress ?: location
        val actionAddress: String?
            get() = location?.takeIf { !navigation.atNativeHome && failure == null && !it.startsWith("file:") }
        val awaitingFirstWebLoad: Boolean
            get() = browser == null && location == null && failure == null && !navigation.atNativeHome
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

        var privateTextCapture: CompanionGecko? = null
        val session: GeckoSession? get() = (browser?.view as? GeckoView)?.session
        val hasWebDocument get() = !navigation.atNativeHome && failure == null && session?.isOpen == true
        var documentRevision = 0L
            private set
        private var loadingInitialDocument = false
        private var activeMedia: MediaSession? = null
        private var mediaAddress: String? = null
        private var mediaPosition: Double? = null
        private var mediaDuration = 0.0
        private var mediaRate = 0.0
        private var mediaObservedAt = 0L
        private var mediaFeatures = MediaSession.Feature.NONE
        var mediaPlaying = false
            private set
        private var loopContext: MenuContext? = null
        private var loopTimer: Runnable? = null
        private var rewinding = false
        private var editorSelection: SelectionActionDelegate? = null
        private var restoreDelegates: (() -> Unit)? = null
        private var menuExtension: WebExtension? = null
        // The session the menu bridge registered on; the page may have dropped its session by the time it closes.
        private var menuEngine: GeckoSession? = null
        private var menuInstalling = false
        private val menuPorts = mutableSetOf<WebExtension.Port>()
        private val menuTargets = mutableMapOf<WebExtension.Port, MenuEngineTarget>()
        private val menuClaims = MenuGestureClaims<WebExtension.Port>()
        private val menuRequests = mutableMapOf<Long, Pair<WebExtension.Port, (JSONObject) -> Boolean>>()
        private var menuRequestId = 0L
        var menuTarget: MenuEngineTarget? = null
        var contextPending: (() -> Unit)? = null
        private var pipTarget: String? = null
        private var pipElementConfirmed = false

        fun targetFor(context: MenuContext): MenuEngineTarget? = menuTarget?.takeIf {
            it.token == context.targetToken && it.revision == documentRevision && it.live && it.port in menuPorts
        }

        fun hasMenuTarget(context: MenuContext) = targetFor(context) != null
        fun hasMediaTarget(context: MenuContext) = hasMenuTarget(context) || activeMediaFor(context) != null
        fun isMediaPlaying(context: MenuContext) = targetFor(context)?.playing ?: mediaPlaying

        fun matchMenuTarget(element: ContextElement, x: Int, y: Int): MenuEngineTarget? = menuTargets.values.lastOrNull {
            menuClaims.canOpen(it.port, it.token) && it.revision == documentRevision && it.live &&
                SystemClock.elapsedRealtime() - it.observedAt <= 2_000 &&
                kotlin.math.abs(it.screenX - x) <= 2 && kotlin.math.abs(it.screenY - y) <= 2 &&
                it.matches(element)
        }

        fun claimMenuTarget(target: MenuEngineTarget?) {
            target?.let { menuClaims.consume(it.port, it.token) }
            menuTarget = target
        }

        private fun updateMenuTarget(port: WebExtension.Port, data: JSONObject, contextEvent: Boolean = false) {
            val previous = menuTargets[port]
            val next = MenuEngineTarget.read(port, documentRevision, data, previous) ?: return
            if (contextEvent) menuClaims.observe(port, next.token)
            else if (!menuClaims.acceptsUpdate(port, next.token)) return
            menuTargets[port] = next
            if (menuTarget?.token == next.token) menuTarget = next
            contextPending?.invoke()
            if (attached === this) mediaControls?.refresh()
        }

        private fun requestMenu(
            target: MenuEngineTarget, operation: String, options: JSONObject = JSONObject(),
            deadlineMillis: Long = 31_000,
            received: (JSONObject) -> Boolean,
        ) {
            if (target.port !in menuPorts || target.revision != documentRevision || !target.live) {
                received(JSONObject().put("ok", false))
                return
            }
            val request = ++menuRequestId
            menuRequests[request] = target.port to received
            try {
                target.port.postMessage(options.put("operation", operation).put("token", target.token).put("request", request))
            } catch (_: RuntimeException) {
                menuRequests.remove(request)?.second?.invoke(JSONObject().put("ok", false))
            }
            menuUi.postDelayed({
                menuRequests.remove(request)?.second?.invoke(JSONObject().put("ok", false).put("request", request))
            }, deadlineMillis)
        }

        fun menuImageSize(context: MenuContext, received: (Long?) -> Unit) {
            val target = targetFor(context)?.takeIf { it.type == "image" }
            if (target == null) { received(null); return }
            requestMenu(target, "file-size", deadlineMillis =
                org.lemma.browser.shell.features.DOWNLOAD_SIZE_DEADLINE_MILLIS) { result ->
                received(if (targetFor(context) === target) org.lemma.browser.shell.features.downloadSize(result) else null)
                true
            }
        }

        fun inspectMenuTarget(context: MenuContext, received: (MenuContext?) -> Unit) {
            val target = targetFor(context)
            if (target == null) { received(null); return }
            requestMenu(target, "inspect") { result ->
                if (result.optBoolean("ok")) result.optJSONObject("state")?.let { updateMenuTarget(target.port, it) }
                val current = targetFor(context)?.takeIf { result.optBoolean("ok") }
                received(current?.let { context.copy(mediaSource = it.sourceKind, mediaPositionSeconds = it.position) })
                true
            }
        }

        fun isPublicMenuImage(url: String, received: (Boolean) -> Unit) {
            val target = menuTarget?.takeIf { it.type == "image" && safeMenuUrl(it.source) == safeMenuUrl(url) }
            if (target == null) { received(false); return }
            // The originating Gecko docshell owns DNS, tracking protection and the anonymous probe.
            requestMenu(target, "public-image") { result ->
                received(result.optBoolean("ok") && result.optBoolean("publicImage"))
                true
            }
        }

        private fun controlMedia(context: MenuContext, operation: String, delta: Int? = null) {
            val target = targetFor(context) ?: return
            requestMenu(target, operation, JSONObject().apply { delta?.let { put("delta", it) } }) { result ->
                result.optJSONObject("state")?.let { updateMenuTarget(target.port, it) }
                true
            }
        }

        fun showLinePlayback(context: MenuContext? = null) {
            if (privateMode || !chromePreferences.lineLook || closed || released) return
            val address = actionAddress ?: return
            val origin = BrowserOrigin.parse(address) ?: return
            val revision = documentRevision
            val id = tabId
            val engine = activeMedia
            fun valid() = !privateLocked && !closed && !released && !retainedForUndo &&
                documentRevision == revision && actionAddress == address && chromePreferences.lineLook &&
                (if (context != null) hasMediaTarget(context) else engine?.isActive == true && activeMedia === engine)
            if (!valid()) return
            val seekable = if (context == null) currentMediaPosition()?.let(::canSeekAbsolute) == true else canSeek(context)
            fun jump(delta: Double) {
                if (!valid()) return
                if (context != null) seekMedia(context, delta)
                else currentMediaPosition()?.let { seekAbsolute((it + delta).coerceIn(0.0, mediaDuration)) }
            }
            val site = siteInformation?.takeIf { it.matches(origin) }
            val playback = LinePlayback(title.ifBlank { origin.host }, origin.host,
                playing = { if (!valid()) null else if (context != null) isMediaPlaying(context) else mediaPlaying },
                playPause = {
                    if (valid()) {
                        if (context != null) toggleMediaPlayback(context)
                        else if (mediaPlaying) engine?.pause() else engine?.play()
                    }
                },
                seek = if (seekable) ::jump else null, background = browserPreferences[BrowserPreferences.BackgroundPlay],
                setBackground = { if (valid()) browserPreferences.set(BrowserPreferences.BackgroundPlay, it) },
                open = { if (valid() && id != null) SwitcherHost().open(id) },
                blockAutoplay = if (site == null) null else ({
                    if (valid() && site.matches(origin)) site.changePermissions(origin,
                        mapOf(SitePermission.AUTOPLAY to PermissionState.OFF)) { saved, undo ->
                        if (saved && valid()) note(resources.getString(R.string.line_autoplay_off),
                            undo?.let { resources.getString(R.string.line_menu_undo) }, undo)
                    }
                }),
            )
            showNavigationDialog(playback.sheet(activity))
        }

        fun showFullscreenMedia(context: MenuContext) {
            if (hasMenuTarget(context) && context.mediaKind == MenuMediaKind.VIDEO) controlMedia(context, "fullscreen")
        }

        fun toggleMediaPlayback(context: MenuContext) {
            if (hasMenuTarget(context)) controlMedia(context, "play")
            else activeMediaFor(context)?.let { if (mediaPlaying) it.pause() else it.play() }
        }

        fun enterMediaPictureInPicture(context: MenuContext) {
            val target = targetFor(context)?.takeIf { it.type in setOf("video", "audio") } ?: return
            pipTarget = target.token
            pipElementConfirmed = false
            requestMenu(target, "fullscreen") { result ->
                pipElementConfirmed = result.optBoolean("ok") && result.optBoolean("fullscreen") &&
                    targetFor(context)?.token == pipTarget
                if (!pipElementConfirmed) pipTarget = null
                finishMenuPictureInPicture()
                true
            }
            menuUi.postDelayed({ if (pipTarget == target.token) pipTarget = null }, 5_000)
        }

        private fun finishMenuPictureInPicture() {
            if (menuCanEnterPictureInPicture(pipTarget, menuTarget?.token, pipElementConfirmed,
                    fullscreenPage === this, attached === this && !closed)) {
                pipTarget = null
                if (menuTarget?.type == "audio") {
                    // An audio element may have no page controls. The PiP artwork is an owner-layer card.
                    val card = LinearLayout(activity).apply {
                        orientation = VERTICAL
                        gravity = Gravity.CENTER
                        setBackgroundColor(Color.BLACK)
                        addView(menuText(activity, resources.getString(R.string.browser_audio_menu), 20).apply { setTextColor(Color.WHITE) })
                        addView(menuText(activity, menuDisplayText(title), 16).apply { setTextColor(Color.WHITE) })
                    }
                    audioPicture?.second?.let(viewport::removeView)
                    viewport.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    audioPicture = this to card
                }
                val entered = try {
                    activity.enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().build())
                } catch (_: IllegalStateException) { false } catch (_: IllegalArgumentException) { false }
                if (!entered) {
                    audioPicture?.second?.let(viewport::removeView)
                    audioPicture = null
                    showNotice(R.string.browser_pip_unavailable)
                }
            }
        }

        fun fetchSelectedResource(stamp: PageStamp, url: String, image: Boolean, raster: Boolean = false, ready: (WebResponse?) -> Unit) {
            val target = menuTarget?.takeIf {
                it.revision == documentRevision && it.live && (if (image) it.source else it.link) == url
            }
            if (target == null) { ready(null); return }
            val disk = Executors.newSingleThreadExecutor()
            val done = java.util.concurrent.atomic.AtomicBoolean()
            var file: File? = null
            var probe: MenuDownloadBuffer? = null
            var bytes = 0L
            var address = url
            var mime = ""
            var disposition = ""
            var resourceRequest: Long? = null
            fun finish(success: Boolean) {
                if (!done.compareAndSet(false, true)) return
                if (!success && resourceRequest != null && target.port in menuPorts) runCatching {
                    target.port.postMessage(JSONObject().put("operation", "resource-cancel").put("request", resourceRequest))
                }
                disk.execute {
                    val accepted = runCatching { success && probe?.finish() == true }.getOrDefault(false)
                    runCatching { probe?.close() }
                    val saved = file
                    val response = runCatching {
                        check(accepted && saved != null && saved.length() == bytes && bytes > 0)
                        val body = object : FileInputStream(saved) {
                            override fun close() { try { super.close() } finally { saved.delete() } }
                        }
                        WebResponse.Builder(address).statusCode(200).header("Content-Type", mime)
                            .header("Content-Disposition", disposition).header("Content-Length", bytes.toString())
                            .body(body).build()
                    }.getOrNull()
                    if (response == null) saved?.delete()
                    activity.runOnUiThread {
                        if (stamp.isCurrent()) ready(response)
                        else BrowserDownloads.discard(response?.body)
                    }
                    disk.shutdown()
                }
            }
            requestMenu(target, if (raster) "raster" else "resource", JSONObject().put("image", image)) { result ->
                result.optLong("request", -1).takeIf { it >= 0 }?.let { resourceRequest = it }
                if (!stamp.isCurrent() || result.optBoolean("resource").not()) {
                    finish(false)
                    true
                } else when (result.optString("phase")) {
                    "start" -> {
                        address = safeMenuUrl(result.optString("url")) ?: ""
                        mime = result.optString("mime").take(256)
                        disposition = result.optString("disposition").take(8192)
                        disk.execute {
                            runCatching {
                                check(probe == null && address.isNotEmpty() && (!privateMode || address.startsWith("https:")))
                                probe = MenuDownloadBuffer(address, mime, image) {
                                    val staged = File.createTempFile("owner-menu-", ".part", activity.cacheDir)
                                    file = staged
                                    FileOutputStream(staged)
                                }
                            }.onFailure { activity.runOnUiThread { finish(false) } }
                        }
                        false
                    }
                    "chunk" -> {
                        val encoded = result.optString("data")
                        val request = result.optLong("request")
                        if (done.get() || encoded.length > 350_000) { finish(false); true }
                        else {
                            disk.execute {
                                val written = runCatching {
                                    check(!done.get())
                                    val chunk = Base64.decode(encoded, Base64.NO_WRAP)
                                    bytes += chunk.size
                                    check(bytes <= MAX_MENU_RESOURCE_BYTES && (!image || bytes <= MAX_MENU_IMAGE_BYTES))
                                    checkNotNull(probe).write(chunk)
                                }.isSuccess
                                activity.runOnUiThread {
                                    if (written && stamp.isCurrent() && target.port in menuPorts) {
                                        target.port.postMessage(JSONObject().put("operation", "resource-ack").put("request", request))
                                    } else finish(false)
                                }
                            }
                            false
                        }
                    }
                    "end" -> { finish(result.optBoolean("ok")); true }
                    else -> { finish(false); true }
                }
            }
        }

        private fun releaseMenuTargets() {
            contextPending = null
            menuTarget = null
            pipTarget = null
            pipElementConfirmed = false
            menuTargets.clear()
            menuClaims.clear()
            val requests = menuRequests.values.toList()
            menuRequests.clear()
            requests.forEach { it.second(JSONObject().put("ok", false)) }
            menuPorts.forEach { runCatching { it.postMessage(JSONObject().put("operation", "release")) } }
        }

        private fun installMenuBridge() {
            val engine = session?.takeIf { it.isOpen } ?: return
            val drain = portDrain
            if (menuExtension != null || menuInstalling) return
            // The page still owns the engine while the mini view is rendering it.
            val owner = browser
            fun installed(extension: WebExtension?) {
                if (browser !== owner) return
                menuInstalling = false
                if (extension == null || closed || released || !engine.isOpen) return
                // Gecko injects into existing documents and queues native connections until this delegate binds.
                menuExtension = extension
                menuEngine = engine
                engine.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
                    override fun onConnect(port: WebExtension.Port) {
                        val sender = port.sender
                        val editsOnly = inheritedDocument(sender.url)
                        if (sender.session !== engine || sender.webExtension.id != MENU_EXTENSION_ID ||
                            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
                            safeMenuUrl(sender.url) == null && !editsOnly || closed || released || session !== engine ||
                            !engine.isOpen || menuExtension !== extension) {
                            port.setDelegate(object : WebExtension.PortDelegate {})
                            closeMenuPort(port)
                            return
                        }
                        menuPorts += port
                        drain.track(port)
                        port.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                if (port !in menuPorts || closed) return
                                val text = message as? String ?: return
                                if (text.length > 360_000) return
                                val data = runCatching { JSONObject(text) }.getOrNull() ?: return
                                when (data.optString("type")) {
                                    "context" -> if (!editsOnly) updateMenuTarget(port, data, contextEvent = true)
                                    "dirty" -> if (data.length() == 1) formEdited = true
                                    "reply" -> {
                                        val request = data.optLong("request", -1)
                                        val pending = menuRequests[request]?.takeIf { it.first === port } ?: return
                                        if (pending.second(data)) menuRequests.remove(request)
                                    }
                                }
                            }
                            override fun onDisconnect(port: WebExtension.Port) {
                                drain.disconnecting(port)
                                menuPorts -= port
                                menuTargets.remove(port)
                                menuClaims.forget(port)
                                if (menuTarget?.port === port) menuTarget = null
                                menuRequests.filterValues { it.first === port }.keys.toList().forEach {
                                    menuRequests.remove(it)?.second?.invoke(JSONObject().put("ok", false))
                                }
                            }
                        })
                    }
                }, MENU_NATIVE_APP)
            }
            menuInstalling = true
            ensureMenuExtension(engine).accept(
                { extension -> activity.runOnUiThread { installed(extension) } },
                { activity.runOnUiThread { installed(null) } },
            )
        }

        fun menuContext(target: MenuTarget) = MenuContext(
            target, privateMode, url = actionAddress, title = pageTitle(this), mediaPage = hasWebDocument && activeMedia?.isActive == true,
        )

        fun activeMediaFor(context: MenuContext): MediaSession? {
            if (context.targetToken != null) return null
            val resolvedDocument = location?.takeIf { context.mediaSource.canCopyAddress(context.mediaUrl) }
            return activeMedia?.takeIf {
                it.isActive && menuMediaTargetMatches(context.mediaUrl, mediaAddress, resolvedDocument)
            }
        }

        fun mediaPositionFor(context: MenuContext): Double? = targetFor(context)?.position ?:
            if (activeMediaFor(context) != null) currentMediaPosition() else null

        fun canSeek(context: MenuContext): Boolean = targetFor(context)?.seekable ?: (activeMediaFor(context) != null &&
            mediaFeatures and MediaSession.Feature.SEEK_TO != 0L && mediaDuration.isFinite() && mediaDuration > 0)

        fun canLoop(context: MenuContext): Boolean = canSeek(context) && mediaPositionFor(context) != null

        fun isLooping(context: MenuContext): Boolean =
            targetFor(context)?.loop ?: (loopContext?.let { it.mediaUrl == context.mediaUrl && activeMediaFor(context) != null } == true)

        private fun absoluteSeekPosition(seconds: Double): Double? =
            companionMediaSeekPosition(seconds, mediaDuration, hasWebDocument && !released &&
                activeMedia?.isActive == true && mediaFeatures and MediaSession.Feature.SEEK_TO != 0L)

        private fun pausedVideo(seconds: Double, apply: Boolean): Boolean {
            if (privateMode || !hasWebDocument || released || !chromePreferences.v12Look) return false
            val owner = session ?: return false
            val page = actionAddress ?: return false
            return pausedVideoSeek?.invoke(owner, page, seconds, apply) == true
        }

        fun canSeekAbsolute(seconds: Double): Boolean = absoluteSeekPosition(seconds) != null || pausedVideo(seconds, false)

        fun seekAbsolute(seconds: Double): Boolean {
            val position = absoluteSeekPosition(seconds) ?: return pausedVideo(seconds, true)
            val engine = activeMedia ?: return false
            engine.seekTo(position, false)
            return true
        }

        fun seekMedia(context: MenuContext, delta: Double) {
            if (hasMenuTarget(context)) { controlMedia(context, "seek", delta.toInt()); return }
            if (!canSeek(context)) return
            val position = currentMediaPosition() ?: return
            activeMediaFor(context)?.seekTo((position + delta).coerceIn(0.0, mediaDuration), false)
        }

        fun toggleLoop(context: MenuContext) {
            if (hasMenuTarget(context)) { controlMedia(context, "loop"); return }
            loopContext = if (isLooping(context)) null else context
            scheduleMediaLoop()
        }

        private fun currentMediaPosition(): Double? {
            val position = mediaPosition ?: return null
            if (!mediaPlaying || !mediaRate.isFinite()) return position
            val seconds = (SystemClock.elapsedRealtime() - mediaObservedAt) / 1000.0
            val current = (position + seconds * mediaRate).coerceAtLeast(0.0)
            return if (mediaDuration.isFinite() && mediaDuration > 0) current.coerceAtMost(mediaDuration) else current
        }

        private fun scheduleMediaLoop() {
            cancelLoopTimer()
            val context = loopContext ?: return
            val engine = activeMediaFor(context) ?: return
            if (!mediaPlaying || rewinding || !canLoop(context)) return
            val delay = menuMediaLoopDelayMillis(currentMediaPosition() ?: return, mediaDuration, mediaRate) ?: return
            val task = Runnable {
                loopTimer = null
                if (!closed && mediaPlaying && activeMediaFor(context) === engine && loopContext === context) {
                    rewinding = true
                    engine.seekTo(0.0, false)
                    engine.play()
                }
            }
            loopTimer = task
            menuUi.postDelayed(task, delay)
        }

        private fun cancelLoopTimer() {
            loopTimer?.let(menuUi::removeCallbacks)
            loopTimer = null
        }

        private fun mediaPlaybackChanged(playing: Boolean) {
            mediaPosition = currentMediaPosition()
            mediaObservedAt = SystemClock.elapsedRealtime()
            mediaPlaying = playing
            scheduleMediaLoop()
            if (attached === this) mediaControls?.refresh()
        }

        private fun resetMediaPlayback() {
            cancelLoopTimer()
            activeMedia = null
            mediaAddress = null
            mediaPosition = null
            mediaDuration = 0.0
            mediaRate = 0.0
            mediaFeatures = MediaSession.Feature.NONE
            mediaPlaying = false
            loopContext = null
            rewinding = false
            if (attached === this) hideMediaControls()
        }

        fun invalidateMenuActions() {
            documentRevision++
            if (attached === this) {
                privateCompanionPanel?.clearStage()
                privateCapture?.suspendPrivateText()
            }
            releaseMenuTargets()
            if (attached === this) {
                dismissMenuSurfaces()
                hideMediaControls()
            }
        }

        fun dismissEditorSelection() {
            val engine = session ?: return
            editorSelection?.onHideAction(engine, SelectionActionDelegate.HIDE_REASON_NO_SELECTION)
            editorSelection?.onDismissClipboardPermissionRequest(engine)
        }

        fun removeMenuDelegates() {
            // Gecko 145 may already have queued a peer disconnect on the UI thread.
            // Retire native ownership first and let the content script disconnect once.
            val ports = menuPorts.toList()
            menuPorts.clear()
            releaseMenuTargets()
            menuExtension?.let { (menuEngine ?: session)?.webExtensionController?.setMessageDelegate(it, null, MENU_NATIVE_APP) }
            menuExtension = null
            menuEngine = null
            ports.forEach(::closeMenuPort)
            resetMediaPlayback()
            restoreDelegates?.invoke()
            restoreDelegates = null
            editorSelection = null
        }

        private fun closeMenuPort(port: WebExtension.Port) {
            runCatching { port.postMessage(JSONObject().put("operation", "close-port")) }
        }

        fun installMenuDelegates() {
            val engine = session ?: return
            val previousContent = engine.contentDelegate
            val previousSelection = engine.selectionActionDelegate
            val previousMedia = engine.mediaSessionDelegate
            val content = previousContent ?: object : GeckoSession.ContentDelegate {}
            val selection = previousSelection ?: BasicSelectionActionDelegate(activity)
            val media = previousMedia ?: object : MediaSession.Delegate {}
            editorSelection = selection

            val shellContent = menuDelegate(GeckoSession.ContentDelegate::class.java, content, object : GeckoSession.ContentDelegate {
                override fun onFirstContentfulPaint(session: GeckoSession) {
                    content.onFirstContentfulPaint(session)
                    firstContent = true
                    if (chromePreferences.lineLook && attached === this@Page && !released) updateToolbar()
                }

                override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: ContextElement) {
                    content.onContextMenu(session, screenX, screenY, element)
                    openContextMenu(this@Page, element, screenX, screenY)
                }

                override fun onCrash(session: GeckoSession) {
                    tabId?.let { siteActivity?.tracker?.closeTab(it, crashed = true) }
                    val crashedAddress = displayAddress?.let { webAddress(it)?.toASCIIString() }
                    invalidateMenuActions()
                    tools?.startNavigation(BLANK)
                    content.onCrash(session)
                    if (chromePreferences.v12Look && !closed) {
                        showFailure(BrowserFailure(BrowserError.NETWORK, crashedAddress, crashed = true))
                    }
                }

                override fun onKill(session: GeckoSession) {
                    tabId?.let { siteActivity?.tracker?.closeTab(it, crashed = true) }
                    val crashedAddress = displayAddress?.let { webAddress(it)?.toASCIIString() }
                    invalidateMenuActions()
                    tools?.startNavigation(BLANK)
                    content.onKill(session)
                    if (chromePreferences.v12Look && !closed) {
                        showFailure(BrowserFailure(BrowserError.NETWORK, crashedAddress, crashed = true, memory = true))
                    }
                }

                override fun onWebAppManifest(session: GeckoSession, manifest: JSONObject) {
                    content.onWebAppManifest(session, manifest)
                    if (!privateMode) tools?.manifest = manifest
                }
            })
            val shellSelection = menuDelegate(SelectionActionDelegate::class.java, selection, object : SelectionActionDelegate {
                override fun onShowActionRequest(session: GeckoSession, selection: Selection) {
                    if (!hasWebDocument || !PageStamp(this@Page).isCurrent() || menuSheet != null) return
                    val editor = SelectionActionDelegate.FLAG_IS_EDITABLE or SelectionActionDelegate.FLAG_IS_PASSWORD
                    if (selection.flags and editor != 0 || selection.text.isBlank()) {
                        removeSelectionToolbar()
                        editorSelection?.onShowActionRequest(session, selection)
                    } else {
                        editorSelection?.onHideAction(session, SelectionActionDelegate.HIDE_REASON_NO_SELECTION)
                        showSelection(this@Page, selection)
                    }
                }

                override fun onHideAction(session: GeckoSession, reason: Int) {
                    selection.onHideAction(session, reason)
                    if (attached === this@Page) removeSelectionToolbar()
                }
            })
            val shellMedia = menuDelegate(MediaSession.Delegate::class.java, media, object : MediaSession.Delegate {
                override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
                    activeMedia = mediaSession
                    media.onActivated(session, mediaSession)
                }

                override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                    resetMediaPlayback()
                    media.onDeactivated(session, mediaSession)
                }

                override fun onFullscreen(
                    session: GeckoSession, mediaSession: MediaSession, enabled: Boolean, meta: MediaSession.ElementMetadata?,
                ) {
                    mediaAddress = meta?.source?.takeIf { enabled }
                    if (loopContext?.let(::activeMediaFor) == null) {
                        loopContext = null
                        cancelLoopTimer()
                    }
                    if (attached === this@Page) mediaControls?.refresh()
                    media.onFullscreen(session, mediaSession, enabled, meta)
                }

                override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) {
                    mediaFeatures = features
                    scheduleMediaLoop()
                    if (attached === this@Page) mediaControls?.refresh()
                    media.onFeatures(session, mediaSession, features)
                }

                override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                    activeMedia = mediaSession
                    mediaPlaybackChanged(true)
                    media.onPlay(session, mediaSession)
                }

                override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                    mediaPlaybackChanged(false)
                    media.onPause(session, mediaSession)
                }

                override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
                    mediaPlaybackChanged(false)
                    media.onStop(session, mediaSession)
                }

                override fun onPositionState(session: GeckoSession, mediaSession: MediaSession, state: MediaSession.PositionState) {
                    mediaPosition = state.position.takeIf { it.isFinite() && it >= 0 }
                    mediaDuration = state.duration
                    mediaRate = state.playbackRate
                    mediaObservedAt = SystemClock.elapsedRealtime()
                    if (state.position < state.duration / 2) rewinding = false
                    scheduleMediaLoop()
                    media.onPositionState(session, mediaSession, state)
                }
            })

            engine.contentDelegate = shellContent
            engine.selectionActionDelegate = shellSelection
            engine.mediaSessionDelegate = shellMedia
            restoreDelegates = {
                if (engine.contentDelegate === shellContent) engine.contentDelegate = previousContent
                if (engine.selectionActionDelegate === shellSelection) engine.selectionActionDelegate = previousSelection
                if (engine.mediaSessionDelegate === shellMedia) engine.mediaSessionDelegate = previousMedia
            }
        }

        var preview: Bitmap? = null
        var previewGeneration = 0
        var released = false
        var painted = false
        var icon: Bitmap? = null
            private set
        private var iconConnection: TabIconConnection.Reader? = null
        private var iconHost: TabIconConnection? = null

        // A tab can bind a new session while the previous one's disconnect callbacks are still queued.
        private lateinit var portDrain: PortDrain<WebExtension.Port>
        private var retainedForUndo = false

        fun setRetainedForUndo(retained: Boolean) {
            if (retainedForUndo == retained) return
            retainedForUndo = retained
            if (retained && chromePreferences.lineLook && !privateMode) invalidatePreview()
            if (retained) {
                siteInformation?.endPageAccess(stopCapture = true)
                lineClosed()
            } else notifiedClosed = false
            if (retained) tabId?.let { siteActivity?.tracker?.closeTab(it) }
            media.setRetained(retained)
            browserSettings?.apply()
            if (retained) {
                cancelOwnerInteraction()
                (browser?.view as? GeckoView)?.session?.setActive(false)
            } else {
                // B45: Undo (or any other end of retention) brings the page back; an inactive session paints nothing.
                reactivate()
            }
        }

        /**
         * B45: the page the owner is looking at must be an active Gecko session. A session left inactive (retained for
         * Undo) or one whose surface was lost while the app was in the background shows a black area until reload.
         */
        fun reactivate() {
            if (closed || released || retainedForUndo) return
            val session = (browser?.view as? GeckoView)?.session ?: return
            if (session.isOpen) session.setActive(true)
        }

        fun cancelSiteInteraction() {
            siteInformation?.unselect()
            if (attached === this) downloadSettings?.cancelDownload()
        }

        fun cancelOwnerInteraction() {
            cancelSiteInteraction()
            cancelFeatureInteraction()
        }

        private fun cancelFeatureInteraction() {
            invalidateMenuActions()
            dismissEditorSelection()
            features.unselect()
            if (privateMode) onSystemOwnerInvalidated(features)
        }

        private fun ownsVisiblePage(): Boolean = isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            !closed && !privateLocked && !pageListCoversPage &&
            !released && !retainedForUndo && !pictureInPicture && !omnibox.isShowing && attached === this &&
            !navigation.atNativeHome && failure == null && !activity.isFinishing && !activity.isDestroyed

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
            media.bindInlineVideo(session, extension)
            media.inlineVideo?.drain = portDrain
            val host = TabIconConnection.bind(session, extension)
            host.drain = portDrain
            iconHost = host
            iconConnection = host.observe(faviconCache,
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
            val ownerOpen = ownerOpenIdentity
            ownerOpenIdentity = null
            if (ownerOpen != null && siteActivity?.identity === ownerOpen) {
                tabId?.let { siteActivity?.request(it, SiteNavigation.USER) }
            }
            loadAfterBind = false
            return try {
                val page = when {
                    privateContexts != null -> profiles.openPrivateRoot(activity, address, profile.context, this)
                    privateMode -> profiles.openPrivate(activity, address, this)
                    else -> profiles.openPersonal(activity, address, this)
                }
                bind(page, address)
                if (loadAfterBind) page.navigate(address)
                page
            } catch (_: IllegalStateException) {
                closeBrowser()
                null
            } catch (_: IOException) {
                closeBrowser()
                null
            }
        }

        fun bind(page: BrowserPage, firstAddress: String) {
            portDrain = sessionPortDrain(drainHandler)
            browser = page
            val view = page.view as GeckoView
            val session = checkNotNull(view.session)
            AndroidPasswordFilling.configure(view, personal = !privateMode)
            view.setTag(R.id.mini_full_tab_media, media)
            view.setTag(R.id.mini_full_tab_downloads, features.downloads)
            bindFavicon()
            // Gecko injects the Reader script into existing pages and queues its port until the delegate binds.
            bindPageTools()
            gecko = GeckoChromeSession(
                session, navigation,
                changed = { if (attached === this) updateToolbar() },
                progressChanged = { percent ->
                    loadProgress = percent
                    if (attached === this) updateToolbar()
                },
                security = { info ->
                    security = info
                    tools?.secure = info.isSecure && !info.isException
                    if (attached === this) updateToolbar()
                },
                scroll = { scrollY ->
                    val hide = scroll.update(scrollY, picture = attached === this && pageTools.pictureOwnsViewport(tools))
                    if (hide != null && attached === this) setAutoHidden(hide)
                },
                overscroll = {
                    if (attached === this && autoHidden && scroll.scrollingDown) setAutoHidden(false)
                },
                loadError = { failedAddress, error ->
                    val target = failedAddress?.let { geckoWebAddress(it)?.toASCIIString() } ?: displayAddress
                    val type = BrowserError.fromGecko(error, offline())
                    val facts = if (chromePreferences.lineLook && type == BrowserError.CERTIFICATE) {
                        org.lemma.browser.shell.chrome.CertificateFacts.from(error.certificate)
                    } else null
                    showFailure(BrowserFailure(type, target, error.code, certificate = facts))
                },
            )
            siteInformation = GeckoSiteInformation(activity, session, browserPreferences, features::unselect) {
                view.session === session && ownsVisiblePage()
            }.also {
                if (chromePreferences.lineLook && !privateMode && tabId != null) {
                    it.openNoticePage = {
                        if (closed || released || retainedForUndo || privateLocked || !activity.hasWindowFocus() ||
                            !isAttachedToWindow || !isShown || activePages[tabId] !== this) false
                        else {
                            if (attached !== this) selectSuggestedTab(tabId)
                            ownsVisiblePage()
                        }
                    }
                }
                it.refreshPolicy(firstAddress)
            }
            browserSettings = GeckoBrowserSettings(session, browserPreferences,
                globalZoomResources = null, retainedForUndo = { retainedForUndo }) {
                if (!closed) showNotice(R.string.b32_runtime_setting_failed)
            }
            installMenuDelegates()
            installMenuBridge()
        }

        private fun bindPageTools(): PageTools.Document? {
            tools?.let { return it }
            val view = browser?.view as? GeckoView ?: return null
            val session = view.session ?: return null
            val runtime = pageToolRuntime(session) ?: return null
            val document = pageTools.createDocument(view, session, runtime, portDrain)
            tools = document
            (pendingAddress ?: location)?.let(document::startNavigation)
            location?.let(document::location)
            document.title = title
            document.secure = security?.let { it.isSecure && !it.isException } == true
            if (painted) document.finishNavigation(true)
            document.readerReady.accept({ document.source.checkDocument() }, {})
            if (attached === this) syncPageTools()
            return document
        }

        fun navigate(address: String, checkInitialAttachment: Boolean) {
            showPopupOrigin = false
            this.checkInitialAttachment = checkInitialAttachment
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
            tabId?.let { siteActivity?.request(it, SiteNavigation.USER) }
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
            tabId?.let { siteActivity?.request(it, SiteNavigation.USER) }
            when {
                navigation.atNativeHome -> {
                    val first = navigation.forwardJumpFromHome(location)
                    navigation.atNativeHome = false
                    if (first != null) {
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
            tabId?.let { siteActivity?.request(it, SiteNavigation.USER) }
            gecko?.jump(entry.index)
            if (attached === this) renderPage(this)
        }

        fun showHome() {
            tabId?.let { siteActivity?.tracker?.closeTab(it) }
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
            tabId?.let { siteActivity?.tracker?.closeTab(it) }
            failure = newFailure
            if (chromePreferences.lineLook) {
                offlineWait.failed(newFailure, if (newFailure.type == BrowserError.OFFLINE) connection?.validated() else null)
            }
            if (chromePreferences.lineLook && !privateMode && newFailure.type == BrowserError.DNS) {
                history?.query({ nearbyHost(newFailure.address, shortcutVisits().map { it.address }) }) { result ->
                    if (!closed && !released && chromePreferences.lineLook && failure === newFailure) {
                        val suggestion = result.getOrNull()
                        if (suggestion != null) {
                            failure = newFailure.copy(nearby = suggestion)
                            if (attached === this) renderPage(this)
                        }
                    }
                }
            }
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
            if (privateCapture === privateTextCapture) privateCapture = null
            privateTextCapture?.close()
            privateTextCapture = null
            tabId?.let(::returnMiniTab)
            removeMenuDelegates()
            menuInstalling = false
            finishLoad()
            browser?.view?.setTag(R.id.mini_full_tab_media, null)
            browser?.view?.setTag(R.id.mini_full_tab_downloads, null)
            media.closeInlineVideo()
            documentGeneration++
            if (attached === this) downloadSettings?.cancelDownload()
            browserSettings?.close()
            browserSettings = null
            siteInformation?.close()
            siteInformation = null
            tools?.close()
            tools = null
            iconConnection?.close()
            iconConnection = null
            iconHost?.retire()
            iconHost = null
            icon = null
            painted = false
            gecko?.close()
            gecko = null
            // B44 (#86): the peers were asked to disconnect above; the session closes once they have.
            val closing = browser
            browser = null
            if (closing != null) {
                closingSessions++
                portDrain.closeThen({}) {
                    try { closing.close() } finally {
                        closingSessions--
                        releaseRootIfClosed()
                    }
                }
            }
            releaseRootIfClosed()
        }

        override fun onTitle(title: String) {
            if (failure != null || navigation.atNativeHome || title.isBlank()) return
            this.title = title
            tools?.title = title
            visits?.onTitle(title)
            if (attached === this) updateTitle(this)
            windowPair?.ownTabsChanged()
            if (privateLocked || released) return
            rememberTitle()
            if (switcherOpen) switcher.refresh()
        }

        private fun rememberTitle() {
            val id = tabId ?: return
            if (navigation.atNativeHome || failure != null) return
            val address = location
            if (store != null && address != startPage && (address == null || store.addressFor(address) == null)) return
            rememberMetadata(id, title = true) { tabs.rememberTitle(id, title) }
        }

        override fun onLocation(location: String) {
            if (location == GeckoChromeSession.ERROR_DOCUMENT || failure != null) return
            val address = geckoWebAddress(location)?.toASCIIString()
                ?: location.takeIf { it.startsWith("file:") }
            val changed = this.location != address
            this.location = address
            bindPageTools()?.location(address)
            pendingAddress = null
            if (address != null) navigation.recordLocation(address)
            if (changed) {
                invalidatePreview()
                clearFavicon()
                cancelOwnerInteraction()
                if (!released && !retainedForUndo) tabActivity.locationChanged(address != null)
            }
            tabId?.let { siteActivity?.tracker?.location(it, location) }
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
            rememberMetadata(id, title = false) { tabs.remember(id, address) }
            if (!retainedForUndo) personalExit?.visit(id, visits?.visitFor(address))
        }

        override fun onPageStart(location: String) {
            documentGeneration++
            features.prompts.retireFile()
            if (attached === this) downloadSettings?.cancelDownload()
            if (location == GeckoChromeSession.ERROR_DOCUMENT || failure != null) return
            beforeUnloadPending = false
            formEdited = false
            media.inlineVideo?.resetDocument()
            browserSettings?.apply()
            navigationRevision++
            loadingInitialDocument = checkInitialAttachment && location != BLANK
            if (menuExtension == null && !menuInstalling) installMenuBridge()
            resetMediaPlayback()
            // Site information owns its reload lifecycle, including the focus needed to ask for autoplay.
            if (privateMode) cancelFeatureInteraction() else invalidateMenuActions()
            clearFavicon()
            painted = false
            tabId?.let { siteActivity?.tracker?.pageStart(it, location) }
            visits?.onPageStart(location)
            pendingAddress = geckoWebAddress(location)?.toASCIIString()
            tools?.startNavigation(pendingAddress ?: location) ?: bindPageTools()
            security = null
            loadProgress = 0
            loadStarted = SystemClock.elapsedRealtime()
            firstContent = false
            scroll.reset()
            removeCallbacks(slowNotice)
            postDelayed(slowNotice, SLOW_LOAD_MS)
            if (chromePreferences.lineLook) postDelayed(slowNotice, LINE_WAIT_MS)
            if (attached === this) {
                setAutoHidden(false)
                updateToolbar()
            }
        }

        private var statusChecked = -1L
        private var stoppedDocument = -1L

        fun inspectMissingPage() {
            if (statusChecked == documentGeneration || stoppedDocument != documentGeneration ||
                !chromePreferences.lineLook || !ownsVisiblePage() || !activity.hasWindowFocus()) return
            val document = tools ?: return
            val address = actionAddress?.takeIf { it == document.url && webAddress(it) != null } ?: return
            val generation = documentGeneration
            statusChecked = generation
            document.source.inspectStatus(address) { short ->
                if (document !== tools || documentGeneration != generation || address != actionAddress ||
                    !chromePreferences.lineLook) return@inspectStatus
                if (!ownsVisiblePage() || !activity.hasWindowFocus()) {
                    statusChecked = -1L
                    return@inspectStatus
                }
                if (short) {
                    showFailure(BrowserFailure(BrowserError.NETWORK, address, missing = true))
                } else {
                    val target = archiveAddress(address, !privateMode)
                    if (target == null) note(resources.getText(R.string.line_missing))
                    else note(resources.getText(R.string.line_missing), resources.getText(R.string.line_missing_copy)) {
                        if (document === tools && documentGeneration == generation && actionAddress == address &&
                            chromePreferences.lineLook && ownsVisiblePage() && activity.hasWindowFocus()) {
                            this@ManualTabView.navigate(target)
                        }
                    }
                }
            }
        }

        override fun onPageStop(success: Boolean) {
            val loaded = success && failure == null
            tools?.finishNavigation(loaded)
            if (loaded && loadingInitialDocument) checkInitialAttachment = false
            loadingInitialDocument = false
            if (!released && !retainedForUndo) tabActivity.loaded(loaded, actionAddress != null)
            if (tabId != null && !released && !retainedForUndo) siteActivity?.let {
                it.sample()
                it.tracker.pageStop(tabId, loaded)
            }
            visits?.onPageStop(loaded)
            if (tabId != null && !released && !retainedForUndo) personalExit?.visit(tabId, visits?.visitFor(location))
            if (loaded && !released && !retainedForUndo && !privateLocked && chromePreferences.lineLook) {
                reference()?.let(lineEvents::loaded)
            }
            finishLoad()
            if (attached === this) updateToolbar()
            painted = loaded
            stoppedDocument = documentGeneration
            if (failure == null) inspectMissingPage()
            if (!loaded || released || privateLocked) return
            rememberTitle()
            loadFavicon()
            if (switcherOpen) uiHandler.postDelayed({ capturePreview(this) }, 180L)
            offerCurrentPdf()
        }

        private fun offerCurrentPdf() {
            val downloads = downloadSettings ?: return
            val source = browser ?: return
            val session = (source.view as GeckoView).session ?: return
            val generation = documentGeneration
            fun current() = ownsVisiblePage() && browser === source && session.isOpen &&
                documentGeneration == generation && downloads.opensPdfInAndroid
            if (!current() || pdfOfferedGeneration == generation) return
            session.isPdfJs().accept({ pdf ->
                if (pdf == true && current() && pdfOfferedGeneration != generation) {
                    pdfOfferedGeneration = generation
                    session.pdfFileSaver.save().accept({ response ->
                        if (response != null && (!current() || !downloads.offer(response, ::current))) {
                            BrowserDownloads.discard(response.body)
                        }
                    }, { if (current()) showNotice(R.string.b32_pdf_unavailable) })
                }
            }, { /* Navigation or teardown can finish while Gecko answers. */ })
        }

        override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            if (privateLocked || closed || released) return GeckoResult.deny()
            // Gecko can request the first URI inside openPersonal/openPrivate. Load it synchronously
            // after binding the site policy so a later omnibox navigation cannot overtake it.
            if (browser == null && request.isDirectNavigation) {
                loadAfterBind = true
                return GeckoResult.deny()
            }
            // The first load can inherit the opener's gesture. A deliberately blank popup
            // can also contain a link before it has a committed web address.
            if (showPopupOrigin && request.hasUserGesture && !request.isRedirect &&
                request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT &&
                (location != null || (openedBlankPopup && request.uri.isNotEmpty() && request.uri != BLANK))) {
                showPopupOrigin = false
                if (attached === this) updateToolbar()
            }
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
            if (target != null && tabId != null && !retainedForUndo && !request.isRedirect && !request.isDirectNavigation &&
                request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) {
                val navigation = if (request.hasUserGesture) SiteNavigation.USER else SiteNavigation.AUTOMATIC
                siteActivity?.request(tabId, navigation)
            }
            return features.links.decide(request)
        }

        override fun onExternalResponse(response: WebResponse): Boolean {
            if (privateLocked) return false
            val session = if (privateMode) null else (browser?.view as? GeckoView)?.session
            if (session != null && BrowserDownloadRetry.receiveBlobReplay(session, response)) return true
            if (!checkInitialAttachment) {
                offerDownload(response)
                return true
            }
            // The initial navigation from a context menu may redirect to a protected attachment.
            // Classify it before offering the existing owner confirmation.
            val input = response.body ?: return true
            val stamp = PageStamp(this)
            if (!stamp.isCurrent()) { BrowserDownloads.discard(input); return true }
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val timeout = Runnable {
                if (finished.compareAndSet(false, true)) {
                    BrowserDownloads.discard(input)
                    if (stamp.isCurrent()) showNotice(R.string.browser_download_failed)
                }
            }
            menuUi.postDelayed(timeout, 10_000)
            menuIo.execute {
                val checked = runCatching {
                    menuCheckedDownloadBody(response.uri, response.headers["Content-Type"].orEmpty(), input)
                }.getOrNull()
                if (!finished.compareAndSet(false, true)) BrowserDownloads.discard(checked)
                else {
                    menuUi.removeCallbacks(timeout)
                    activity.runOnUiThread {
                        if (!stamp.isCurrent()) BrowserDownloads.discard(checked)
                        else if (checked == null) showNotice(R.string.browser_download_failed)
                        else offerDownload(WebResponse.Builder(response.uri).statusCode(response.statusCode).apply {
                            response.headers.forEach { (name, value) -> header(name, value) }
                        }.body(checked).build())
                    }
                }
            }
            return true
        }

        private fun offerDownload(response: WebResponse) {
            val generation = documentGeneration
            if (downloadSettings?.offer(response) { ownsVisiblePage() && generation == documentGeneration } != true) {
                features.download(response)
            }
        }

        override fun onFullScreen(fullScreen: Boolean) {
            if (privateLocked || pageListCoversPage || attached !== this || navigation.atNativeHome || failure != null) {
                if (fullScreen) browser?.exitFullScreen()
                return
            }
            if (fullScreen) {
                dismissMenuSurfaces()
                hideFind()
                omnibox.dismiss()
                fullscreenPage = this
            } else if (fullscreenPage === this) fullscreenPage = null
            fullscreen.show(fullScreen)
            updateChrome()
            if (fullScreen) finishMenuPictureInPicture() else {
                pipTarget = null
                audioPicture?.takeIf { it.first === this }?.second?.let(viewport::removeView)
                if (audioPicture?.first === this) audioPicture = null
            }
        }

        override fun onPopup(location: String, create: (BrowserPage.Events) -> BrowserPage): BrowserPage? =
            openPopup(this, createdProfileVersion, location, create)

        override fun onCloseRequest() {
            if (tabId == null) dismissPopup(this)
        }
    }

    private fun flushSwitchMetadata() {
        for (write in switchMetadata.values) rememberMetadata(write)
        switchMetadata.clear()
    }

    private fun rememberMetadata(id: String, title: Boolean, action: () -> Unit) {
        // Coalesce metadata for existing peers while the reservation holds the tray's disk revision.
        if (tabs.switchPending) {
            // Keep the final event's position as well as its value. A navigation clears
            // the old title, so a later title must still run after that navigation.
            switchMetadata.remove(id to title)
            switchMetadata[id to title] = action
        } else rememberMetadata(action)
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

    private fun capturePreview(page: Page?, retries: Int = 2) {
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
                    } else if (frame.isUncomposed()) {
                        // B45: a frame taken before the compositor painted is black; it would stay as the thumbnail.
                        frame.recycle()
                        if (retries > 0) uiHandler.postDelayed({ if (!closed) capturePreview(page, retries - 1) }, 400L)
                    } else {
                        val scale = minOf(1f, PREVIEW_WIDTH.toFloat() / frame.width, PREVIEW_HEIGHT.toFloat() / frame.height)
                        val width = (frame.width * scale).toInt().coerceAtLeast(1)
                        val height = (frame.height * scale).toInt().coerceAtLeast(1)
                        val preview = Bitmap.createScaledBitmap(frame, width, height, true)
                        if (preview !== frame) frame.recycle()
                        page.preview = preview
                        putAwayPictures.remove(id)
                        switcher.updatePreview(id, preview)
                    }
                }
            }, {})
        } catch (_: RuntimeException) {
            // A viewport can be detached before its compositor is ready.
        }
    }

    private inner class SwitcherHost : TabSwitcher.Host {
        override val secondPage get() = sideId
        override val privateAvailable get() = openPrivate != null
        override val sendToWebAvailable get() = !privateMode && sendToWeb != null

        override fun switchProfile() {
            if (privateLocked || closed) return
            switchWindow(list = true)
        }

        override fun open(id: String) {
            vacantPrivateId = null
            if (selectFullTab(id, touchIfSelected = true)) {
                libraryTabTimes?.noteUse(id)
                if (dockedPages) syncViews() else closeSwitcher()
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

        override fun destination(route: String) {
            if (!closed && !privateLocked) workspaceDestination?.invoke(route) ?: leaveBrowser()
        }

        private fun active() = !closed && switcherOpen && !privateLocked && chromePreferences.lineLook

        override fun lockPrivateNow() {
            if (active() && !privateMode && preferences.lockPrivateTabs) windowPair?.lockPrivateNow()
        }

        override fun addInGroup(id: String) {
            if (!active() || !canOpenTab() || tabs.snapshot.groups.none { it.id == id }) return
            val opened = this@ManualTabView.change {
                tabs.open(nativeHome = true)
                tabs.snapshot.selected?.let { tabs.addToGroup(listOf(it), id) }
                tabs.setGroupCollapsed(id, false)
            }
            if (opened) closeSwitcher()
        }

        override fun places(): List<Way>? = if (!active() || privateMode) null
            else services.ways?.invoke()?.let { LineWays.table(it, omniboxTabs()) }

        override fun openPlace(way: Way) {
            if (!active() || privateMode || services.ways == null) return
            when (way.to) {
                "web:tabs", "web:open-pages", "web:pages" -> switcher.onBackPressed()
                "web:reading" -> openLibrary(LibraryPage.READING_LIST)
                "web:history" -> openLibrary(LibraryPage.HISTORY)
                "web:stars" -> openLibrary(LibraryPage.BOOKMARKS)
                "web:downloads" -> openLibrary(LibraryPage.DOWNLOADS)
                else -> if (way.to.startsWith("https://")) openAddress(way.to) else services.openWay?.invoke(way.to)
            }
        }

        override fun openAddress(address: String) {
            if (active() && webAddress(address) != null) openNewTab(address, checkInitialAttachment = true)
        }

        override fun submit(words: String) {
            if (!active() || (!privateMode && services.ways != null && words.startsWith('/'))) return
            when (val input = addressBarInput(words)) {
                is AddressBarInput.Web -> openAddress(input.address)
                is AddressBarInput.Ask -> chromePreferences.searchAddress(words)?.let(::openAddress)
                else -> showNotice(R.string.invalid_address)
            }
        }

        override fun searchStars(words: String, answer: (List<Pair<String, String>>) -> Unit) {
            if (!active() || privateMode || words.isBlank()) return
            history?.query({ bookmarks(words, 6) }) { result ->
                if (active()) answer(result.getOrNull().orEmpty().map { it.title to it.address })
            }
        }

        override fun close(ids: List<String>, label: Int) {
            if (privateMode && (windowPair != null || chromePreferences.lineLook)) closePrivate(ids)
            else change { rememberUndo(tabs.closeTabs(ids), label) }
        }

        override fun closeAll() {
            // Only an opted-in Private tray treats Close all as Stop, including popups and Undo.
            if (hasPrivateRoots) activity.finish()
            else close(tabs.snapshot.tabs.map(ManualTab::id), R.string.switcher_tabs_closed)
        }

        override fun closeGroup(id: String) {
            if (privateMode && (windowPair != null || chromePreferences.lineLook)) closePrivate(tabs.snapshot.tabs.filter { it.groupId == id }.map(ManualTab::id))
            else change { rememberUndo(tabs.closeGroup(id), R.string.switcher_group_closed) }
        }

        override val oneList: Boolean get() = windowPair != null &&
            (privateMode || chromePreferences.profileRoutingEnabled() || windowPair.others.tabs.isNotEmpty())

        override val sharedTiles: List<SharedTile> get() = windowPair?.others?.let { others ->
            val kind = if (privateMode) TabProfileKind.PERSONAL else TabProfileKind.PRIVATE
            others.tabs.map { SharedTile(it.key, kind, it.number, others.locked) }
        }.orEmpty()

        override val sharedTitles: Map<SharedTabKey, String> get() = windowPair?.others?.titles.orEmpty()

        override fun reference(id: String): String = profileForTab(id).ref

        override fun sharedOrder(): List<String> {
            val own = tabs.snapshot.tabs.map { profileForTab(it.id) }
            val openers = own.associate { it.ref to it.openerRef }
            return windowPair?.others?.arrange(own.map(TabProfile::ref), openers::get) ?: own.map(TabProfile::ref)
        }

        override fun openShared(tab: SharedTabKey) {
            if (privateLocked || closed) return
            // The owner chose a page: Back from there returns to this window's page, not to its list.
            windowPair?.onceHidden = { if (!closed) closeSwitcher() }
            if (!showOther(ShowRequest(tab))) windowPair?.onceHidden = null
        }

        override fun closeShared(tab: SharedTabKey) { windowPair?.closeOther(tab) }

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
            tabSettingsOpener?.invoke() ?: showBrowserSettings()
        }

        override fun openerByTab(): Map<String, String> = personalOpeners(
            tabProfiles.filterKeys { id -> tabs.snapshot.tabs.any { it.id == id } }, privateMode,
        )

        override val liveTask: LineTask? get() = currentTask?.takeIf { lineTaskSource != null }

        override fun openTask(task: LineTask) {
            if (task == liveTask && !privateLocked) lineTaskSource?.open(task)
        }

        override fun loadedMentions(tabId: String, prefix: String): Int {
            if (privateMode || privateLocked || closed || !chromePreferences.lineLook) return 0
            val page = activePages[tabId] ?: return 0
            if (page.released || page.profile.kind != TabProfileKind.PERSONAL || page.switchingProfile ||
                page.session?.settings?.usePrivateMode != false || page.isLoading || page.failure != null) return 0
            return pageTools.loadedMentions(tabId, prefix)
        }

        override fun soundingIds(): Set<String> = activePages.filterValues { it.mediaPlaying }.keys

        override fun presentation(tab: ManualTab): TabSwitcher.Presentation {
            val page = activePages[tab.id]
            val address = addressFor(tab)
            val hostname = address?.let(::webAddress)?.host
            return TabSwitcher.Presentation(
                title = page?.let(::pageTitle)?.takeUnless { it == resources.getString(R.string.tab_loading) || it.isBlank() }
                    ?: tab.title.takeIf { it.isNotBlank() }
                    ?: hostname
                    ?: resources.getString(R.string.new_tab),
                host = hostname,
                preview = page?.preview.takeIf { canRenderThumbnails() } ?: if (!privateMode && chromePreferences.lineLook &&
                    !privateLocked && page == null && putAwayPictures.size() > 0 &&
                    activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0 &&
                    activity.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == false) {
                    putAwayPictures.get(tab.id)?.takeUnless { it.isRecycled }
                } else null,
                favicon = page?.icon ?: address?.let { faviconCache.get(it) },
                badge = if (privateMode) null else badgeProvider?.badgeFor(tab.id),
            )
        }

        private fun addressFor(tab: ManualTab): String? {
            val page = activePages[tab.id]
            if (page?.browser != null || page?.failure != null) return page.actionAddress
            return tabStartAddress(tab)?.let { webAddress(it)?.toASCIIString() }
        }
    }

    companion object {
        private const val BLANK = "about:blank"
        // The tab store persists web addresses and uses an empty address for the host's start page.
        private const val BLANK_TAB_ADDRESS = "https://blank-tab.lemma.invalid/"
        private const val ASK_PREFIX = "@ask "
        private const val WIDE_DP = 700
        private const val SLOW_LOAD_MS = 8_000L
        private const val LINE_WAIT_MS = 5_000L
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
            leavePrivate: () -> Unit,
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
