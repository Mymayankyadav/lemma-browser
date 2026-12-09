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
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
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
import org.lemma.browser.core.BrowserPage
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
import org.lemma.browser.shell.features.BrowserFullscreen
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.history.HistoryControls
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.HistoryVisits
import org.lemma.browser.shell.memory.KeptMemorySink
import org.lemma.browser.shell.memory.MemoryInboxControls
import org.lemma.browser.shell.newtab.NewTabDestination
import org.lemma.browser.shell.newtab.NewTabHooks
import org.lemma.browser.shell.newtab.NewTabPage
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.OmniboxHostHooks
import org.lemma.browser.shell.omnibox.OmniboxOverlay
import org.lemma.browser.shell.omnibox.OmniboxTab
import org.lemma.browser.shell.omnibox.SuggestionProvider
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import java.io.File
import java.io.IOException
import android.widget.FrameLayout.LayoutParams as FrameParams

/** The foreground shell owns regular tabs, their views, and the transient windows they open. */
class ManualTabView private constructor(
    private val activity: Activity,
    private val startPage: String,
    private val privateMode: Boolean,
    private val store: PersonalTabStore?,
    private val openPrivate: (() -> Unit)?,
    extraControls: List<View>,
) : LinearLayout(activity), AutoCloseable {
    private val profiles = ProfileManager(activity)
    // Private activities never construct a personal history, memory, or pinned-answer store.
    private val history = if (privateMode) null else HistoryStore.personal(activity)
    private val historyControls = history?.let { HistoryControls(activity, it, ::navigate) }
    private val memories = if (privateMode) null else MemoryInboxControls(activity)
    private val answers = if (privateMode) null else AttachedAskPanel(activity, ::navigate)
    private val ask = if (privateMode) null else AskControls(activity, ::finishQuestion, ::sendQuestion)
    private val preferences = BrowserChromePreferences(activity)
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
        save = { before, after -> store?.save(before, after) },
    )
    private val pages = mutableMapOf<String, Page>()
    private val popups = mutableListOf<Page>()
    private var attached: Page? = null
    private var closed = false
    private var trayWasVisible = false

    private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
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
    private val tabRow = LinearLayout(activity)
    private val newTab = button(R.string.new_tab) { openNewTab() }.apply { id = R.id.browser_new_tab }
    private val tray = LinearLayout(activity).apply {
        id = R.id.browser_tab_tray
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        addView(TextView(activity).apply {
            setText(if (privateMode) R.string.private_tabs else R.string.personal_tabs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
        addView(HorizontalScrollView(activity).apply { addView(tabRow) })
        addView(LinearLayout(activity).apply {
            addView(newTab)
            if (privateMode) addView(button(R.string.done_private_tabs) { activity.finish() })
            else if (openPrivate != null) addView(button(R.string.private_tabs, openPrivate))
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
    private var newTabHooks = NewTabHooks()
    private var navigationRules: BrowserNavigationRules? = null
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
            openTray = { if (popups.isEmpty()) setTrayVisible(true) },
        ),
    )
    private val omnibox = OmniboxOverlay(
        activity, privateMode, preferences, history, ::omniboxTabs, ::navigate, ::selectSuggestedTab, ::share,
        onDismiss = ::afterOmniboxDismissed,
        askActions = ask?.actions,
        onQueryChanged = { query -> ask?.update(addressBarInput(query)) },
    )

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
        content.addView(toolbar.top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content.addView(viewportArea, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        content.addView(fullscreenControls)
        content.addView(notices)
        content.addView(tray)
        extraControls.forEach(content::addView)
        content.addView(findSlot)
        answers?.view?.let(content::addView)
        content.addView(toolbar.bottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // Keep the host's vertical shell contract while layering the omnibox over the page.
        addView(FrameLayout(activity).apply {
            addView(content, FrameParams(MATCH_PARENT, MATCH_PARENT))
            addView(omnibox.view, FrameParams(MATCH_PARENT, MATCH_PARENT))
        }, LayoutParams(MATCH_PARENT, 0, 1f))
        updatePlacement()
        update { tabs.initialize() }
        if (restoreFailed) showNotice(R.string.tab_restore_failed)
    }

    data class SelectedTab(val id: String, val address: String)

    /** Read the current selection on a user-initiated handoff. Pop-ups and private pages stay local. */
    fun selectedPersonalTab(): SelectedTab? {
        if (privateMode) return null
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
        newTabHooks = hooks
        if (!closed && homePage.isInitialized()) homePage.value.setHooks(hooks)
    }

    /** Only an explicitly kept summary crosses this boundary; history rows never do. */
    fun setKeptMemorySink(sink: KeptMemorySink?) {
        if (!closed) memories?.keptSink = sink
    }

    /** Adds host denials to the existing navigation policy; it cannot grant or relax a rule. */
    fun setNavigationRules(rules: BrowserNavigationRules?) {
        if (!closed) navigationRules = rules
    }

    /** Presents an already-denied native navigation together with its technical rule reason. */
    fun showRuleBlockedPage(address: String, reason: String = resources.getString(R.string.browser_rule_detail)) {
        val page = attached?.takeUnless { closed } ?: return
        val target = webAddress(address)?.toASCIIString() ?: return
        page.showFailure(BrowserFailure(BrowserError.RULE, target, reason = reason), retainsPage = true)
    }

    fun openOmnibox() = showOmnibox(forAsk = false)

    /** Handles browser UI and tab history. The activity handles leaving the browser. */
    fun handleBack(): Boolean = when {
        closed -> false
        omnibox.dismiss() -> true
        fullscreenPage != null -> {
            leaveFullscreen()
            true
        }
        findBar != null -> {
            hideFind()
            true
        }
        else -> backInTab()
    }

    private fun backInTab(): Boolean {
        if (attached?.move(back = true) == true) return true
        popups.lastOrNull()?.let {
            dismissPopup(it)
            return true
        }
        if (tray.visibility != VISIBLE) return false
        setTrayVisible(false)
        return true
    }

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        pictureInPicture = enabled
        updateChrome()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        updatePlacement()
        preferenceObserver = preferences.observeChromeChanges { updatePlacement() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
                if (privateMode) leaveBrowser() else activity.onBackPressed()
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
        toolbar.place(position, preferences.toolbarShortcut, wide, tabStrip)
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

    private fun effectiveAddressPosition() = if (wide) AddressBarPosition.TOP else preferences.addressBarPosition

    private fun update(change: () -> Unit) {
        try {
            change()
            notices.visibility = GONE
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
        }
        val state = tabs.snapshot
        val surviving = state.tabs.mapTo(mutableSetOf(), ManualTab::id)
        (pages.keys - surviving).forEach { id -> pages.remove(id)?.let(::closePage) }
        if (state.tabs.isEmpty()) {
            activity.finish()
            return
        }
        renderTray(state)
        renderWideTabs(state)
        val selected = state.tabs.first { it.id == state.selected }
        showPage(pages.getOrPut(selected.id) {
            Page(selected.id, manualTabStartAddress(selected, startPage))
        })
    }

    private fun renderTray(snapshot: TabSnapshot) {
        newTab.isEnabled = snapshot.tabs.size + popups.size < MAX_TABS
        tabRow.removeAllViews()
        snapshot.tabs.forEachIndexed { index, tab ->
            val label = tabNumber(index)
            tabRow.addView(LinearLayout(activity).apply {
                addView(tabButton(label, snapshot.selected == tab.id) { update { tabs.select(tab.id) } })
                addView(ImageButton(activity).apply {
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    contentDescription = resources.getString(R.string.close_tab, label)
                    minimumWidth = dp(48)
                    minimumHeight = dp(48)
                    setOnClickListener { update { tabs.close(tab.id) } }
                })
            })
        }
    }

    private fun renderWideTabs(snapshot: TabSnapshot) {
        if (!wide) return
        wideTabs.removeAllViews()
        snapshot.tabs.forEachIndexed { index, tab ->
            val label = pages[tab.id]?.let(::pageTitle)?.takeUnless { it == resources.getString(R.string.tab_loading) }
                ?: if (tab.address == NATIVE_NEW_TAB_ADDRESS) resources.getString(R.string.new_tab)
                else tab.address?.let(::browserDisplayAddress)?.first ?: tabNumber(index)
            wideTabs.addView(tabButton(label, tab.id == snapshot.selected) {
                if (popups.isEmpty()) update { tabs.select(tab.id) }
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
            attached?.features?.unselect()
            leaveFullscreen()
            hideFind()
            navigationDialog?.dismiss()
            omnibox.dismiss()
            setAutoHidden(false, animate = false)
            page.scroll.resetMovement()
            attached = page
            renderPage(page)
        }
        updateToolbar()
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
        if (closed || tabs.snapshot.tabs.size + popups.size >= MAX_TABS) return
        popups.firstOrNull()?.let(::dismissPopup)
        val current = tabs.snapshot.selected
        update { tabs.open(nativeHome = true) }
        if (current == tabs.snapshot.selected) return
        setTrayVisible(false)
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
        if (popups.isEmpty() && !omnibox.isShowing) update { tabs.selectAdjacent(direction) }
    }

    private fun toggleTrayOrClosePopup() {
        val popup = popups.lastOrNull()
        if (popup != null) dismissPopup(popup)
        else setTrayVisible(tray.visibility != VISIBLE)
    }

    private fun setTrayVisible(visible: Boolean) {
        tray.visibility = if (visible) VISIBLE else GONE
        if (visible) setAutoHidden(false)
        updateToolbar()
    }

    private fun showOmnibox(forAsk: Boolean) {
        if (closed || attached == null || fullscreenPage != null || pictureInPicture || omnibox.isShowing) return
        hideFind()
        setTrayVisible(false)
        setAutoHidden(false)
        content.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        omnibox.showAskStatus(answers?.status)
        omnibox.show(if (forAsk) null else attached?.displayAddress, effectiveAddressPosition(), toolbar.address)
        if (forAsk) findViewById<EditText>(R.id.browser_address)?.apply {
            setText(ASK_PREFIX)
            setSelection(text.length)
        }
    }

    private fun afterOmniboxDismissed() {
        content.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        ask?.hide()
    }

    private fun omniboxTabs(): List<OmniboxTab> = tabs.snapshot.tabs.mapIndexed { index, row ->
        val page = pages[row.id]
        val address = if (page == null) manualTabStartAddress(row, startPage) else page.actionAddress
        val web = address?.let { webAddress(it)?.toASCIIString() }
        val title = when {
            page != null -> pageTitle(page)
            address == null -> newTabTitle()
            web == null -> tabNumber(index)
            else -> ""
        }
        OmniboxTab(row.id, web, title, privateMode)
    }

    private fun selectSuggestedTab(id: String) {
        if (closed || tabs.snapshot.tabs.none { it.id == id }) return
        omnibox.dismiss()
        popups.firstOrNull()?.let(::dismissPopup)
        setTrayVisible(false)
        update { tabs.select(id) }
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
        if (closed) return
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
                page.browser?.reload()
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
        navigationDialog?.dismiss()
        navigationDialog = AlertDialog.Builder(activity)
            .setTitle(if (back) R.string.browser_back_history else R.string.browser_forward_history)
            .setItems(labels) { _, index -> if (attached === page) page.jump(entries[index]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return true
    }

    private fun showSiteInformation() {
        val page = attached ?: return
        val address = page.displayAddress ?: return
        val host = browserDisplayAddress(address)?.first ?: return
        val state = resources.getString(page.siteStatus)
        AlertDialog.Builder(activity)
            .setTitle(R.string.browser_site_info_title)
            .setMessage("$host\n$state")
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun bookmarkPage() {
        val page = attached ?: return
        page.actionAddress?.let { historyControls?.saveBookmark(it, page.title) }
    }

    private fun openMenu(anchor: View) {
        val page = attached ?: return
        val browser = page.browser.takeUnless { page.navigation.atNativeHome || page.failure != null }
        PopupMenu(activity, anchor).apply {
            menu.add(if (privateMode) R.string.browser_new_private_tab else R.string.new_tab)
                .setEnabled(tabs.snapshot.tabs.size + popups.size < MAX_TABS)
                .setOnMenuItemClickListener { openNewTab(); true }
            if (!privateMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                menu.add(R.string.browser_new_private_tab).setOnMenuItemClickListener {
                    PrivateTabsActivity.open(activity, BLANK)
                    true
                }
            }
            historyControls?.let { controls ->
                menu.add(R.string.history_save_bookmark).setEnabled(page.actionAddress != null)
                    .setOnMenuItemClickListener { if (attached === page) bookmarkPage(); true }
                menu.add(R.string.history_visits).setOnMenuItemClickListener { controls.showHistory(); true }
                menu.add(R.string.history_bookmarks).setOnMenuItemClickListener { controls.showBookmarks(); true }
            }
            memories?.let { controls ->
                menu.add(R.string.memory_browsing).setOnMenuItemClickListener { controls.open(); true }
            }
            answers?.let { panel ->
                menu.add(R.string.ask_pinned_answers).setOnMenuItemClickListener { panel.showPins(); true }
            }
            if (browser != null && fullscreen.supportsPictureInPicture) {
                menu.add(R.string.browser_picture_in_picture).setOnMenuItemClickListener {
                    if (attached === page) fullscreen.enterPictureInPicture()
                    true
                }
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
            menu.add(R.string.browser_back_to_workspace).setOnMenuItemClickListener { leaveBrowser(); true }
            show()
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
        if (attached !== opener || !activity.hasWindowFocus()) return null
        if (location.isNotEmpty() && location != BLANK && webAddress(location) == null) return null
        if (tabs.snapshot.tabs.size + popups.size >= MAX_TABS) {
            showNotice(R.string.popup_capacity)
            return null
        }
        val popup = Page(isPopup = true)
        val child = try {
            create(popup)
        } catch (_: IllegalStateException) {
            showNotice(R.string.tab_open_failed)
            return null
        }
        popup.bind(child)
        if (popups.isEmpty()) trayWasVisible = tray.visibility == VISIBLE
        popups.add(popup)
        setTrayVisible(false)
        showPage(popup)
        return child
    }

    private fun dismissPopup(popup: Page) {
        val index = popups.indexOf(popup)
        if (index < 0) return
        while (popups.size > index) closePage(popups.removeAt(popups.lastIndex))
        val parent = popups.lastOrNull()
        if (parent != null) {
            showPage(parent)
        } else {
            setTrayVisible(trayWasVisible)
            pages[tabs.snapshot.selected]?.let(::showPage)
        }
    }

    private fun closePage(page: Page) {
        if (attached === page) {
            leaveFullscreen()
            hideFind()
            viewport.removeAllViews()
            attached = null
        }
        page.features.close()
        page.closeBrowser()
    }

    private fun leaveBrowser() {
        if (activity.isFinishing) return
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
            for (index in 0 until content.childCount) {
                val child = content.getChildAt(index)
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
        updateToolbar()
        requestApplyInsets()
    }

    private fun setAutoHidden(hide: Boolean, animate: Boolean = true) {
        if (hide && (tray.visibility == VISIBLE || omnibox.isShowing || fullscreenPage != null)) return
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
                searchTerms = page?.displayAddress?.let(preferences::searchTerms),
                siteStatus = page?.siteStatus ?: R.string.browser_site_info_title,
                backHistory = page?.navigation?.canMove(back = true) == true,
                forward = page?.navigation?.canMove(back = false) == true,
                tabCount = tabs.snapshot.tabs.size,
                popup = popups.isNotEmpty(),
                trayOpen = tray.visibility == VISIBLE,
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
        activity.title = pageTitle(page)
        if (wide) renderWideTabs(tabs.snapshot)
    }

    private fun showNotice(message: Int) {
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
        navigationRules = null
        preferenceObserver?.close()
        preferenceObserver = null
        backRegistration?.close()
        backRegistration = null
        navigationDialog?.dismiss()
        omnibox.close()
        historyControls?.close()
        memories?.close()
        answers?.close()
        leaveFullscreen()
        hideFind()
        popups.asReversed().forEach(::closePage)
        popups.clear()
        pages.values.forEach(::closePage)
        pages.clear()
    }

    private inner class Page(
        val tabId: String? = null,
        private var initialAddress: String? = null,
        isPopup: Boolean = false,
    ) : BrowserPage.Events {
        val features = ManualPageFeatures(activity, privateMode) { !closed && attached === this }
        override val promptDelegate get() = features.prompts
        override val permissionDelegate get() = features.permissions
        override val mediaSessionDelegate get() = features.media
        val navigation = NavigationState().apply {
            hasNativeHome = initialAddress == null && !isPopup
            atNativeHome = hasNativeHome
        }
        val scroll = ChromeScroll(dp(16))
        var browser: BrowserPage? = null
            private set
        private var gecko: GeckoChromeSession? = null
        private val visits = history?.let { store ->
            HistoryVisits(store) { if (!closed) showNotice(R.string.history_unavailable) }
        }
        var title = resources.getString(R.string.tab_loading)
        private var location: String? = null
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
            features.unselect()
            failure = null
            failureRetainsPage = false
            if (wasHome) {
                closeBrowser()
                navigation.resetWebHistory()
                navigation.atNativeHome = false
                location = null
                title = resources.getString(R.string.tab_loading)
            }
            pendingAddress = address
            if (browser == null) initialAddress = address
            else browser?.navigate(address)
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
                    } else remember(location)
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
            features.unselect()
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
            remember(NATIVE_NEW_TAB_ADDRESS)
            if (attached === this) renderPage(this)
        }

        fun showFailure(newFailure: BrowserFailure, retainsPage: Boolean = false) {
            failure = newFailure
            failureRetainsPage = retainsPage
            finishLoad()
            features.unselect()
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
            gecko?.close()
            gecko = null
            browser?.close()
            browser = null
        }

        override fun onTitle(title: String) {
            if (failure != null || title.isBlank()) return
            this.title = title
            visits?.onTitle(title)
            if (attached === this && !navigation.atNativeHome) updateTitle(this)
        }

        override fun onLocation(location: String) {
            if (location == GeckoChromeSession.ERROR_DOCUMENT || failure != null) return
            val address = geckoWebAddress(location)?.toASCIIString()
                ?: location.takeIf { it.startsWith("file:") }
            val changed = this.location != address
            this.location = address
            pendingAddress = null
            if (changed) features.unselect()
            if (address != null) navigation.hasWebPage = true
            visits?.onLocation(location)
            if (attached === this) {
                if (changed) hideFind()
                updateToolbar()
            }
            if (!navigation.atNativeHome && location != BLANK) remember(location)
        }

        private fun remember(location: String?) {
            if (tabId == null || store == null) return
            try {
                tabs.remember(tabId, location?.let(store::addressFor))
            } catch (_: IOException) {
                showNotice(R.string.tab_save_failed)
            }
        }

        override fun onPageStart(location: String) {
            if (location == GeckoChromeSession.ERROR_DOCUMENT || failure != null) return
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
            visits?.onPageStop(success && failure == null)
            finishLoad()
            if (attached === this) updateToolbar()
        }

        override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            val target = geckoWebAddress(request.uri)?.toASCIIString()
            val denial = target?.let {
                navigationDenial(navigationRules, it, resources.getString(R.string.browser_rule_unavailable))
            }
            if (denial != null) {
                showFailure(BrowserFailure(BrowserError.RULE, target, reason = denial), retainsPage = true)
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            return features.links.decide(request)
        }

        override fun onExternalResponse(response: org.mozilla.geckoview.WebResponse): Boolean {
            features.download(response)
            return true
        }

        override fun onFullScreen(fullScreen: Boolean) {
            if (attached !== this) {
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

    companion object {
        private const val BLANK = "about:blank"
        private const val ASK_PREFIX = "@ask "
        private const val WIDE_DP = 700
        private const val SLOW_LOAD_MS = 8_000L

        fun personal(
            activity: Activity,
            startPage: String,
            openPrivate: (() -> Unit)? = null,
            extraControls: List<View> = emptyList(),
        ): ManualTabView = ManualTabView(
            activity, startPage, false,
            PersonalTabStore(File(activity.noBackupFilesDir, "manual-personal-tabs.v1"), startPage),
            openPrivate, extraControls,
        )

        internal fun privateTabs(activity: Activity, startPage: String): ManualTabView =
            ManualTabView(activity, startPage, true, null, null, emptyList())
    }
}
