// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.chrome.v12PopupContext
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.AskChatTransport
import org.lemma.browser.shell.ask.AskControls
import org.lemma.browser.shell.ask.AttachedAskPanel
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.ask.addressBarSubmission
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.lemma.browser.shell.features.BrowserFullscreen
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.history.HistoryControls
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.HistoryVisits
import org.lemma.browser.shell.memory.KeptMemorySink
import org.lemma.browser.shell.memory.MemoryInboxControls
import org.lemma.browser.shell.settings.AddressBarPosition
import org.lemma.browser.shell.settings.BrowserActivityActions
import org.lemma.browser.shell.settings.BrowserDownloadSettings
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.BrowserSettingsHost
import org.lemma.browser.shell.settings.GeckoBrowserSettings
import org.lemma.browser.shell.settings.Homepage
import org.lemma.browser.shell.settings.PdfViewer
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.settings.openBrowserSettingsDialog
import org.lemma.browser.shell.siteinfo.ClaudeSiteAccessHost
import org.lemma.browser.shell.siteinfo.GeckoSiteInformation
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.io.IOException

/** The foreground shell owns regular tabs, their views, and the transient windows they open. */
class ManualTabView private constructor(
    private val activity: Activity,
    private val startPage: String,
    private val privateMode: Boolean,
    private val store: PersonalTabStore?,
    openPrivate: (() -> Unit)?,
    extraControls: List<View>,
) : LinearLayout(activity), AutoCloseable, BrowserActivityActions {
    /** B28/B29 and host features share the same typed, persisted settings. */
    val browserPreferences = BrowserPreferences.from(activity)
    private val profiles = ProfileManager(activity)
    // Private activities never construct a personal history, memory, or pinned-answer store.
    private val history = if (privateMode) null else HistoryStore.personal(activity)
    private val historyControls = history?.let { HistoryControls(activity, it, ::navigate) }
    private val memories = if (privateMode) null else MemoryInboxControls(activity)
    private val answers = if (privateMode) null else AttachedAskPanel(activity, ::navigate)
    private var attachedChat: AskChatTransport? = null
    private val ask = AskControls(activity, ::finishQuestion, ::sendQuestion)
    private val fullscreen = BrowserFullscreen(activity, privateMode)
    private var fullscreenPage: Page? = null
    private var pictureInPicture = false
    private val hiddenChrome = mutableMapOf<View, Int>()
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
    private val viewport = GeckoPageFrame(activity)
    private val pageTitle = TextView(activity).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val notices = TextView(activity).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val tabRow = LinearLayout(activity)
    private val newTab = button(R.string.new_tab) { update { tabs.open() } }
    private val tray = LinearLayout(activity).apply {
        orientation = VERTICAL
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
    private val tabsButton = button(R.string.tabs) {
        tray.visibility = if (tray.visibility == VISIBLE) GONE else VISIBLE
    }
    private val closePopup = button(R.string.close_popup) { popups.lastOrNull()?.let(::dismissPopup) }
    private val address = EditText(activity).apply {
        id = R.id.browser_address
        setHint(R.string.ask_address_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setSingleLine()
        setSelectAllOnFocus(true)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateAddressActions()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_GO || enter) {
                submitAddress()
                true
            } else {
                false
            }
        }
    }
    private val findSlot = FrameLayout(activity)
    private var findBar: FindBar? = null
    private var attached: Page? = null
    private var closed = false
    private var trayWasVisible = true
    private var settingsHost = BrowserSettingsHost()
    private var claudeSiteAccessHost: ClaudeSiteAccessHost? = null
    private var browserSettingsDialog: Dialog? = null
    private var siteInformationDialog: Dialog? = null
    private val downloadSettings = if (privateMode) null else BrowserDownloadSettings(activity, browserPreferences,
        readerAvailable = { PdfViewer.LEMMA_READER in settingsHost.downloads?.pdfViewers.orEmpty() }) {
        browserSettingsDialog?.window?.decorView
    }
    private val siteInformationChip = ImageButton(activity).apply {
        id = R.id.browser_site_information
        setImageResource(android.R.drawable.ic_dialog_info)
        contentDescription = resources.getString(R.string.b32_open_site_information)
        minimumWidth = (48 * resources.displayMetrics.density).toInt()
        minimumHeight = minimumWidth
        setOnClickListener { showSiteInformation() }
    }
    private val addressPill = LinearLayout(activity).apply {
        id = R.id.browser_address_pill
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = (48 * resources.displayMetrics.density).toInt()
        addView(siteInformationChip, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(address, LayoutParams(0, WRAP_CONTENT, 1f))
    }
    private val actionRow = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(tabsButton)
        addView(closePopup)
        addView(Button(activity).apply {
            setText(R.string.page_menu)
            isAllCaps = false
            setOnClickListener { openMenu(this) }
        })
    }
    private val preferenceObserver = browserPreferences.observe { key ->
        if (key === BrowserPreferences.AddressBar) post { if (!closed) placeAddressBar() }
    }

    private val addressFocusChanged = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        if (new === address) {
            updateAddressActions()
        } else if (old === address || old?.parent === ask.actions) {
            historyControls?.hideSuggestions()
            // A keyboard or accessibility click can focus the Ask button before its listener runs.
            if (new?.parent !== ask.actions) {
                ask.hide()
                refreshAddress()
            }
        }
    }

    data class SelectedTab(val id: String, val address: String)

    /** Read the current selection on a user-initiated handoff. Pop-ups and private pages stay local. */
    fun selectedPersonalTab(): SelectedTab? {
        if (privateMode) return null
        val page = attached ?: return null
        return SelectedTab(page.tabId ?: return null, page.location ?: return null)
    }

    /** The phone supplies the transport for an already-attached owner-visible chat on the UI thread. */
    fun setAttachedAskChat(chat: AskChatTransport?) {
        if (privateMode || closed) return
        attachedChat = chat
        answers?.attach(chat)
        ask.setAttached(chat != null)
        updateAddressActions()
    }

    /** Only an explicitly kept summary crosses this boundary; history rows never do. */
    fun setKeptMemorySink(sink: KeptMemorySink?) {
        if (!closed) memories?.keptSink = sink
    }

    /** Hosts register merged features; unregistered destinations are absent from Settings. */
    fun setBrowserSettingsHost(host: BrowserSettingsHost) {
        if (!closed) settingsHost = host
    }

    /** A default-browser VIEW intent opens a validated web address in a new Personal tab. */
    override fun openExternalAddress(location: String) {
        if (closed || privateMode) return
        val target = webAddress(location)?.toASCIIString() ?: return
        if (tabs.snapshot.tabs.size >= MAX_TABS) {
            showNotice(R.string.popup_capacity)
            return
        }
        browserSettingsDialog?.dismiss()
        popups.firstOrNull()?.let(::dismissPopup)
        update {
            tabs.open()
            tabs.snapshot.selected?.let { tabs.remember(it, target) }
        }
    }

    /** A20 owns verified grants, durable revocation and phone/passkey approval. */
    fun setClaudeSiteAccessHost(host: ClaudeSiteAccessHost?) {
        if (!closed && !privateMode) claudeSiteAccessHost = host
    }

    /** The B28 site chip and menu call the same origin-bound sheet. */
    fun showSiteInformation() {
        if (closed) return
        val page = attached ?: return
        val site = page.siteInformation ?: return
        clearAddressFocus()
        siteInformationDialog?.dismiss()
        siteInformationDialog = site.show(page.location, if (privateMode) null else claudeSiteAccessHost) {
            siteInformationDialog = null
        }
    }

    /** Native entry point for the browser menu and A23's host Settings route. */
    fun showBrowserSettings() {
        if (closed || browserSettingsDialog?.isShowing == true) return
        clearAddressFocus()
        siteInformationDialog?.dismiss()
        val host = settingsHost.copy(
            privateMode = privateMode,
            siteSettings = if (privateMode) null else attached?.siteInformation,
            backgroundPlayAvailable = !privateMode,
            pictureInPictureAvailable = fullscreen.supportsPictureInPicture,
            downloads = settingsHost.downloads ?: downloadSettings?.controls,
        )
        browserSettingsDialog = openBrowserSettingsDialog(activity, browserPreferences, host,
            getSession = { (attached?.browser?.view as? GeckoView)?.session }) { browserSettingsDialog = null }
    }

    /** The Activity forwards its platform callback; dialogs/focus changes never trigger picture-in-picture. */
    override fun onUserLeaveHint() {
        if (!closed && fullscreenPage != null && browserSettingsDialog?.isShowing != true &&
            siteInformationDialog?.isShowing != true && browserPreferences[BrowserPreferences.PictureInPictureOnLeave]
        ) {
            fullscreen.enterPictureInPicture()
        }
    }

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        pictureInPicture = enabled
        if (enabled) attached?.siteInformation?.unselect()
        updateChrome()
    }

    init {
        orientation = VERTICAL
        viewTreeObserver.addOnGlobalFocusChangeListener(addressFocusChanged)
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
        addView(pageTitle)
        addView(viewport, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(fullscreenControls)
        addView(notices)
        addView(tray)
        extraControls.forEach(::addView)
        addView(findSlot)
        answers?.view?.let(::addView)
        historyControls?.suggestionsView?.let(::addView)
        addView(ask.actions)
        addView(addressPill)
        addView(actionRow)
        placeAddressBar()
        closePopup.visibility = GONE
        update { tabs.initialize() }
        if (restoreFailed) showNotice(R.string.tab_restore_failed)
    }

    private fun update(change: () -> Unit) {
        try {
            change()
            notices.visibility = GONE
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
        }
        val state = tabs.snapshot
        val surviving = state.tabs.mapTo(mutableSetOf(), ManualTab::id)
        (pages.keys - surviving).forEach { id ->
            pages.remove(id)?.let(::closePage)
        }
        if (state.tabs.isEmpty()) {
            activity.finish()
            return
        }
        renderTray(state)
        val selected = state.tabs.first { it.id == state.selected }
        showPage(pages.getOrPut(selected.id) { Page(selected.id, selected.address ?: homepage()) })
    }

    private fun homepage(): String = if (privateMode) startPage else when (val value = browserPreferences[BrowserPreferences.Homepage]) {
        Homepage.LemmaNewTab -> startPage
        Homepage.Blank -> "about:blank"
        is Homepage.Url -> value.value
    }

    private fun placeAddressBar() {
        removeView(addressPill)
        val index = if (browserPreferences[BrowserPreferences.AddressBar] == AddressBarPosition.TOP) {
            indexOfChild(viewport)
        } else indexOfChild(actionRow)
        addView(addressPill, index.coerceAtLeast(0))
        requestLayout()
    }

    private fun renderTray(snapshot: TabSnapshot) {
        tabsButton.text = resources.getQuantityString(R.plurals.tab_count, snapshot.tabs.size, snapshot.tabs.size)
        newTab.isEnabled = snapshot.tabs.size < MAX_TABS
        tabRow.removeAllViews()
        snapshot.tabs.forEachIndexed { index, tab ->
            val label = resources.getString(
                if (privateMode) R.string.private_tab_number else R.string.personal_tab_number, index + 1,
            )
            tabRow.addView(LinearLayout(activity).apply {
                addView(Button(activity).apply {
                    text = label
                    isAllCaps = false
                    isSelected = tab.id == snapshot.selected
                    setOnClickListener { update { tabs.select(tab.id) } }
                })
                addView(ImageButton(activity).apply {
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    contentDescription = resources.getString(R.string.close_tab, label)
                    val minSize = (48 * resources.displayMetrics.density).toInt()
                    minimumWidth = minSize
                    minimumHeight = minSize
                    setOnClickListener { update { tabs.close(tab.id) } }
                })
            })
        }
    }

    private fun showPage(page: Page) {
        if (attached !== page) {
            siteInformationDialog?.dismiss()
            downloadSettings?.cancelDownload()
            attached?.features?.unselect()
            attached?.siteInformation?.unselect()
            leaveFullscreen()
            hideFind()
            clearAddressFocus()
            viewport.removeAllViews()
            attached = page
            renderPage(page)
        }
        val popupVisible = popups.isNotEmpty()
        tabsButton.visibility = if (popupVisible) GONE else VISIBLE
        closePopup.visibility = if (popupVisible) VISIBLE else GONE
    }

    private fun renderPage(page: Page) {
        val browser = page.browser ?: page.open()
        if (browser != null) {
            viewport.addView(browser.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            page.title = resources.getString(R.string.tab_open_failed)
            viewport.addView(button(R.string.tab_retry) {
                viewport.removeAllViews()
                renderPage(page)
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }
        updateTitle(page)
        refreshAddress()
    }

    private fun submitAddress() {
        when (val input = addressBarSubmission(address.text.toString())) {
            is AddressBarInput.Web -> navigate(input.address)
            is AddressBarInput.Ask -> {
                updateAddressActions()
                if (attachedChat != null) sendQuestion(input.question)
            }
            else -> address.error = resources.getString(R.string.invalid_address)
        }
    }

    private fun updateAddressActions() {
        if (!address.hasFocus() || closed || fullscreenPage != null || pictureInPicture) return
        val text = address.text.toString()
        historyControls?.suggest(text)
        ask.update(addressBarInput(text))
    }

    private fun sendQuestion(question: String) {
        if (closed || privateMode || !activity.hasWindowFocus()) return
        answers?.send(question) { finishQuestion(question) }
    }

    private fun finishQuestion(question: String) {
        if (!closed && address.text.toString().trim() == question) {
            clearAddressFocus()
            refreshAddress()
        }
    }

    private fun navigate(location: String) {
        val target = webAddress(location)?.toASCIIString() ?: return
        address.error = null
        hideFind()
        clearAddressFocus()
        attached?.features?.unselect()
        attached?.siteInformation?.unselect()
        downloadSettings?.cancelDownload()
        attached?.browser?.navigate(target)
    }

    private fun editingAddress() = address.hasFocus() || ask.actions.hasFocus()

    private fun refreshAddress() {
        if (!editingAddress()) address.setText(attached?.location.orEmpty())
    }

    private fun clearAddressFocus() {
        if (editingAddress()) {
            activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(address.windowToken, 0)
            requestFocus()
        }
        address.error = null
    }

    private fun openMenu(anchor: View) {
        val page = attached ?: return
        val browser = page.browser ?: return
        PopupMenu(v12PopupContext(activity), anchor).apply {
            menu.add(R.string.b32_open_site_information).setOnMenuItemClickListener { showSiteInformation(); true }
            if (!privateMode) menu.add(R.string.b32_open_browser_settings)
                .setOnMenuItemClickListener { showBrowserSettings(); true }
            historyControls?.let { controls ->
                menu.add(R.string.history_save_bookmark).setEnabled(page.location != null).setOnMenuItemClickListener {
                    if (attached === page) page.location?.let { controls.saveBookmark(it, page.title) }
                    true
                }
                menu.add(R.string.history_visits).setOnMenuItemClickListener { controls.showHistory(); true }
                menu.add(R.string.history_bookmarks).setOnMenuItemClickListener { controls.showBookmarks(); true }
            }
            memories?.let { controls ->
                menu.add(R.string.memory_browsing).setOnMenuItemClickListener { controls.open(); true }
            }
            answers?.let { panel ->
                menu.add(R.string.ask_pinned_answers).setOnMenuItemClickListener { panel.showPins(); true }
            }
            if (fullscreen.supportsPictureInPicture) {
                menu.add(R.string.browser_picture_in_picture).setOnMenuItemClickListener {
                    if (attached === page) fullscreen.enterPictureInPicture()
                    true
                }
            }
            menu.add(R.string.reload_page).setOnMenuItemClickListener {
                if (attached === page) {
                    hideFind()
                    browser.reload()
                }
                true
            }
            menu.add(R.string.desktop_site).setCheckable(true).setChecked(browser.desktopSite)
                .setOnMenuItemClickListener {
                    if (attached === page) {
                        hideFind()
                        browser.setDesktopSite(!browser.desktopSite)
                    }
                    true
                }
            menu.add(R.string.share_page).setEnabled(page.location != null).setOnMenuItemClickListener {
                if (attached === page) page.location?.let(::share)
                true
            }
            menu.add(R.string.find_in_page).setOnMenuItemClickListener {
                if (attached === page) showFind(browser)
                true
            }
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
        clearAddressFocus()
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
        if (location.isNotEmpty() && location != "about:blank" && webAddress(location) == null) return null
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
        popup.browser = child
        configurePage(popup, child)
        if (popups.isEmpty()) trayWasVisible = tray.visibility == VISIBLE
        popups.add(popup)
        tray.visibility = GONE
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
            tray.visibility = if (trayWasVisible) VISIBLE else GONE
            val selected = tabs.snapshot.selected
            pages[selected]?.let(::showPage)
        }
    }

    private fun closePage(page: Page) {
        if (attached === page) {
            siteInformationDialog?.dismiss()
            downloadSettings?.cancelDownload()
            leaveFullscreen()
            hideFind()
            viewport.removeAllViews()
            attached = null
        }
        page.browserSettings?.close()
        page.siteInformation?.close()
        page.features.close()
        page.browser?.close()
    }

    private fun configureAutofill(page: BrowserPage) {
        AndroidPasswordFilling.configure(page.view as GeckoView, personal = !privateMode)
    }

    private fun configurePage(page: Page, browser: BrowserPage) {
        configureAutofill(browser)
        val view = browser.view as GeckoView
        val session = view.session ?: return
        page.siteInformation = GeckoSiteInformation(activity, session, browserPreferences, page.features::unselect) {
            view.session === session && isAttachedToWindow && isShown &&
                windowVisibility == VISIBLE && !closed && attached === page &&
                !activity.isFinishing && !activity.isDestroyed
        }
        page.browserSettings = GeckoBrowserSettings(session, browserPreferences, globalZoomResources = resources) {
            if (!closed) showNotice(R.string.b32_runtime_setting_failed)
        }
    }

    override fun onDetachedFromWindow() {
        browserSettingsDialog?.dismiss()
        attached?.siteInformation?.unselect()
        downloadSettings?.cancelDownload()
        super.onDetachedFromWindow()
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
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child === viewport || child === fullscreenControls) continue
                hiddenChrome.putIfAbsent(child, child.visibility)
                child.visibility = GONE
            }
        } else {
            hiddenChrome.forEach { (view, visibility) -> view.visibility = visibility }
            hiddenChrome.clear()
        }
        fullscreenControls.visibility = if (fullscreenPage != null && !pictureInPicture) VISIBLE else GONE
        requestApplyInsets()
    }

    private fun updateTitle(page: Page) {
        activity.title = page.title
        pageTitle.text = page.title
    }

    private fun showNotice(message: Int) {
        notices.setText(message)
        notices.visibility = VISIBLE
    }

    private fun button(label: Int, action: () -> Unit) = Button(activity).apply {
        setText(label)
        isAllCaps = false
        setOnClickListener { action() }
    }

    override fun close() {
        if (closed) return
        closed = true
        preferenceObserver.close()
        browserSettingsDialog?.dismiss()
        siteInformationDialog?.dismiss()
        claudeSiteAccessHost = null
        downloadSettings?.close()
        viewTreeObserver.removeOnGlobalFocusChangeListener(addressFocusChanged)
        historyControls?.close()
        memories?.close()
        answers?.close()
        attachedChat = null
        ask.hide()
        leaveFullscreen()
        hideFind()
        popups.asReversed().forEach(::closePage)
        popups.clear()
        pages.values.forEach(::closePage)
        pages.clear()
    }

    private inner class Page(val tabId: String? = null, private val initialAddress: String = startPage) :
        BrowserPage.Events {
        val features = ManualPageFeatures(activity, privateMode) { !closed && attached === this }
        override val promptDelegate get() = features.prompts
        override val permissionDelegate get() = features.permissions
        override val mediaSessionDelegate get() = features.media
        var browser: BrowserPage? = null
        var siteInformation: GeckoSiteInformation? = null
        var browserSettings: GeckoBrowserSettings? = null
        private var documentGeneration = 0L
        private var pdfOfferedGeneration = -1L
        private val visits = history?.let { store ->
            HistoryVisits(store) { if (!closed) showNotice(R.string.history_unavailable) }
        }
        var title: String = resources.getString(R.string.tab_loading)
        var location: String? = null
            private set

        fun open(): BrowserPage? = try {
            openManualTabPage(
                privateMode, initialAddress,
                openPrivate = { profiles.openPrivate(activity, it, this) },
                openPersonal = { profiles.openPersonal(activity, it, this) },
                configure = { page ->
                    browser = page
                    configurePage(this, page)
                },
                navigate = BrowserPage::navigate,
            )
        } catch (_: IllegalStateException) {
            null
        } catch (_: IOException) {
            null
        }

        override fun onTitle(title: String) {
            this.title = title
            visits?.onTitle(title)
            if (attached === this) updateTitle(this)
        }

        override fun onLocation(location: String) {
            val address = geckoWebAddress(location)?.toASCIIString()
            val changed = this.location != address
            this.location = address
            if (changed) {
                if (attached === this) siteInformationDialog?.dismiss()
                if (attached === this) downloadSettings?.cancelDownload()
                features.unselect()
            }
            visits?.onLocation(location)
            if (attached === this) {
                if (changed) hideFind()
                refreshAddress()
            }
            if (tabId != null && store != null && location != "about:blank") {
                try {
                    tabs.remember(tabId, store.addressFor(location))
                } catch (_: IOException) {
                    showNotice(R.string.tab_save_failed)
                }
            }
        }

        override fun onPageStart(location: String) {
            documentGeneration++
            browserSettings?.apply()
            visits?.onPageStart(location)
        }

        override fun onPageStop(success: Boolean) {
            visits?.onPageStop(success)
            if (success) offerCurrentPdf()
        }

        private fun offerCurrentPdf() {
            val downloads = downloadSettings ?: return
            val source = browser ?: return
            val session = (source.view as GeckoView).session ?: return
            val generation = documentGeneration
            fun current() = !closed && attached === this && browser === source &&
                documentGeneration == generation && session.isOpen && downloads.opensPdfInAndroid
            if (!current() || pdfOfferedGeneration == generation) return
            session.isPdfJs().accept({ pdf ->
                if (pdf == true && current() && pdfOfferedGeneration != generation) {
                    pdfOfferedGeneration = generation
                    session.pdfFileSaver.save().accept({ response ->
                        if (response != null) {
                            if (current()) downloads.offer(response, ::current)
                            else BrowserDownloads.discard(response.body)
                        }
                    }, { if (current()) showNotice(R.string.b32_pdf_unavailable) })
                }
            }, { /* Navigation/teardown can finish while Gecko answers the document query. */ })
        }

        override fun onLoadRequest(request: org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest) =
            features.links.decide(request)

        override fun onExternalResponse(response: org.mozilla.geckoview.WebResponse): Boolean {
            if (downloadSettings?.offer(response) { !closed && attached === this } == true) return true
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
                clearAddressFocus()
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
