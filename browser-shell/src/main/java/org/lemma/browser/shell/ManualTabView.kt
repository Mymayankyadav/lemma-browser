// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
import java.lang.ref.WeakReference
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.AskChatTransport
import org.lemma.browser.shell.ask.AskControls
import org.lemma.browser.shell.ask.AttachedAskPanel
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.ask.addressBarSubmission
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.lemma.browser.shell.features.BrowserDownloadRetry
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserFullscreen
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.features.downloadOrigin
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
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The foreground shell owns regular tabs, their views, and the transient windows they open. */
class ManualTabView private constructor(
    private val activity: Activity,
    private val startPage: String,
    private val privateMode: Boolean,
    private val store: PersonalTabStore?,
    openPrivate: (() -> Unit)?,
    extraControls: List<View>,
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
            }, ::clearLibraryTabs, GeckoBrowsingDataStorage { personalSession()?.isOpen == true })
        }
    }
    private var library: BrowserLibrary? = null
    private var downloadReader: ((Uri, String) -> Unit)? = null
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
        save = { before, after ->
            store?.save(before, after)
            libraryTabTimes?.synchronize(before, after)
        },
    )
    private val pages = mutableMapOf<String, Page>()
    private val popups = mutableListOf<Page>()
    private val viewport = FrameLayout(activity)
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

    /** The host can supply an on-device Reader for saved PDFs in personal Downloads. */
    fun setDownloadReader(reader: ((Uri, String) -> Unit)?) {
        if (privateMode || closed) return
        downloadReader = reader
        library?.readerChanged()
    }

    /** Open the same personal library surface used by the browser menu. */
    fun openLibrary(page: LibraryPage) {
        val store = history ?: return
        if (closed) return
        clearAddressFocus()
        attached?.features?.unselect()
        val current = library ?: BrowserLibrary(activity, store, checkNotNull(downloads), checkNotNull(browsingData),
            ::currentLibraryPage, ::navigate, ::openLibraryTabs, { PrivateTabsActivity.open(activity, it) },
            { downloadReader }, ::generateCurrentPdf, ::downloadContext).also { library = it }
        current.show(page)
    }

    /** B30's host menu can add the current personal page to the same Reading list. */
    fun addCurrentPageToReadingList() {
        val (address, title) = currentLibraryPage() ?: return
        history?.addReadingList(address, title) { result ->
            if (!closed) showNotice(if (result.isSuccess) R.string.library_added_to_reading_list else R.string.library_error)
        }
    }

    /** B30's Quick delete calls the same range policy as the library confirmation. */
    fun clearData(range: ClearDataRange, types: Set<ClearDataType>, finished: (Result<ClearDataResult>) -> Unit) {
        val coordinator = if (closed) null else browsingData
        if (coordinator == null) finished(Result.failure(IllegalStateException("Personal browser is unavailable")))
        else coordinator.clearData(range, types, finished)
    }

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        pictureInPicture = enabled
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
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(address, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(tabsButton)
            addView(closePopup)
            addView(Button(activity).apply {
                setText(R.string.page_menu)
                isAllCaps = false
                setOnClickListener { openMenu(this) }
            })
        })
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
        refreshTabs()
    }

    private fun refreshTabs() {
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
        showPage(pages.getOrPut(selected.id) { Page(selected.id, selected.address ?: startPage) })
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
                    setOnClickListener { update {
                        tabs.select(tab.id)
                        libraryTabTimes?.noteUse(tab.id)
                    } }
                })
                addView(ImageButton(activity).apply {
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    contentDescription = resources.getString(R.string.close_tab, label)
                    val minSize = (48 * resources.displayMetrics.density).toInt()
                    minimumWidth = minSize
                    minimumHeight = minSize
                    setOnClickListener { update {
                        val previous = tabs.snapshot.selected
                        tabs.close(tab.id)
                        val selected = tabs.snapshot.selected
                        if (selected != null && selected != previous) libraryTabTimes?.noteUse(selected)
                    } }
                })
            })
        }
    }

    private fun showPage(page: Page) {
        if (attached !== page) {
            attached?.features?.unselect()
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
        attached?.tabId?.let { libraryTabTimes?.noteUse(it) }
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
        val page = attached
        val browser = page?.browser
        PopupMenu(activity, anchor).apply {
            historyControls?.let { controls ->
                menu.add(R.string.history_save_bookmark).setEnabled(page?.location != null).setOnMenuItemClickListener {
                    if (page != null && attached === page) page.location?.let { controls.saveBookmark(it, page.title) }
                    true
                }
                menu.add(R.string.history_visits).setOnMenuItemClickListener { openLibrary(LibraryPage.HISTORY); true }
                menu.add(R.string.history_bookmarks).setOnMenuItemClickListener { openLibrary(LibraryPage.BOOKMARKS); true }
                menu.add(R.string.library_reading_list).setOnMenuItemClickListener { openLibrary(LibraryPage.READING_LIST); true }
                menu.add(R.string.library_downloads).setOnMenuItemClickListener { openLibrary(LibraryPage.DOWNLOADS); true }
            }
            memories?.let { controls ->
                menu.add(R.string.memory_browsing).setOnMenuItemClickListener { controls.open(); true }
            }
            answers?.let { panel ->
                menu.add(R.string.ask_pinned_answers).setOnMenuItemClickListener { panel.showPins(); true }
            }
            if (page == null || browser == null) {
                if (menu.size() > 0) show()
                return@apply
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
                    page.tabId?.let { libraryTabTimes?.noteUse(it) }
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
            if (history != null) {
                menu.add(R.string.library_add_to_reading_list).setEnabled(page.location != null).setOnMenuItemClickListener {
                    if (attached === page) addCurrentPageToReadingList()
                    true
                }
                menu.add(R.string.library_save_offline).setEnabled(page.location != null).setOnMenuItemClickListener {
                    if (attached === page) saveCurrentPageForOfflineReading()
                    true
                }
            }
            show()
        }
    }

    private fun currentLibraryPage(): Pair<String, String>? {
        if (privateMode || closed) return null
        val page = attached ?: return null
        return (page.location ?: return null) to page.title
    }

    private fun personalSession() = if (privateMode || closed) null else (attached?.browser?.view as? GeckoView)?.session

    private fun downloadContext(address: String): org.mozilla.geckoview.GeckoSession? {
        if (privateMode || closed) return null
        val origin = downloadOrigin(address) ?: return null
        return (listOfNotNull(attached) + pages.values + popups).asSequence()
            .filter { it.location?.let(::downloadOrigin) == origin }
            .mapNotNull { (it.browser?.view as? GeckoView)?.session }
            .firstOrNull { it.isOpen }
    }

    private fun openLibraryTabs(addresses: List<String>): Int {
        if (privateMode || closed) return 0
        val targets = addresses.mapNotNull { webAddress(it)?.toASCIIString() }
        val capacity = MAX_TABS - tabs.snapshot.tabs.size
        if (capacity == 0 || targets.isEmpty()) return 0
        popups.firstOrNull()?.let(::dismissPopup)
        var opened = 0
        update {
            for (address in targets.take(capacity)) {
                tabs.open()
                val id = checkNotNull(tabs.snapshot.selected)
                pages[id] = Page(id, address)
                opened++
                tabs.remember(id, store?.addressFor(address))
            }
        }
        if (opened > 0 && opened < targets.size) {
            notices.text = resources.getString(R.string.library_tabs_partially_opened, opened, targets.size)
            notices.visibility = VISIBLE
        }
        return opened
    }

    private fun clearLibraryTabs(since: Long, until: Long): Int {
        check(!closed)
        val before = tabs.snapshot.tabs.map(ManualTab::id)
        val removing = libraryTabTimes?.inWindow(before, since, until).orEmpty()
        if (removing.isEmpty()) return 0
        if (tabs.snapshot.selected in removing) popups.firstOrNull()?.let(::dismissPopup)
        try {
            removing.forEach(tabs::close)
        } finally {
            val replacement = tabs.snapshot.tabs.singleOrNull()?.id
            if (replacement != null && replacement !in before) pages[replacement] = Page(replacement, "about:blank")
            refreshTabs()
        }
        return removing.size
    }

    private fun generateCurrentPdf(address: String, finished: (Result<InputStream>) -> Unit) {
        val normalized = webAddress(address)?.toASCIIString()
        val page = (listOfNotNull(attached) + pages.values).firstOrNull { normalized != null && it.location == normalized }
        val session = (page?.browser?.view as? GeckoView)?.session
        if (privateMode || closed || page == null || session?.isOpen != true) {
            finished(Result.failure(IOException("Open the original page before trying again")))
            return
        }
        val revision = page.navigationRevision
        try {
            session.saveAsPdf().accept({ body ->
                if (body == null) finished(Result.failure(IOException("No PDF was produced")))
                else if (closed || page.location != normalized || page.navigationRevision != revision) {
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
        configureAutofill(child)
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
            leaveFullscreen()
            hideFind()
            viewport.removeAllViews()
            attached = null
        }
        page.features.close()
        page.browser?.close()
    }

    private fun configureAutofill(page: BrowserPage) {
        AndroidPasswordFilling.configure(page.view as GeckoView, personal = !privateMode)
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
        viewTreeObserver.removeOnGlobalFocusChangeListener(addressFocusChanged)
        library?.close()
        library = null
        downloadReader = null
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
        val features = ManualPageFeatures(activity, privateMode,
            sourceSession = downloadOwner.let { owner -> { address -> owner.get()?.downloadContext(address) } },
        ) { !closed && attached === this }
        override val promptDelegate get() = features.prompts
        override val permissionDelegate get() = features.permissions
        override val mediaSessionDelegate get() = features.media
        var browser: BrowserPage? = null
        private val visits = history?.let { store ->
            HistoryVisits(store) { if (!closed) showNotice(R.string.history_unavailable) }
        }
        var title: String = resources.getString(R.string.tab_loading)
        var location: String? = null
            private set
        var navigationRevision = 0L
            private set
        private val tabActivity = LibraryTabActivity { tabId?.let { libraryTabTimes?.noteUse(it) } }

        fun open(): BrowserPage? = try {
            val page = if (privateMode) {
                profiles.openPrivate(activity, initialAddress, this)
            } else {
                profiles.openPersonal(activity, initialAddress, this)
            }
            page.also { browser = it; configureAutofill(it) }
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
                features.unselect()
                tabActivity.locationChanged(address != null)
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

        override fun onPageStart(location: String) { navigationRevision++; visits?.onPageStart(location) }

        override fun onPageStop(success: Boolean) {
            tabActivity.loaded(success, location != null)
            visits?.onPageStop(success)
        }

        override fun onLoadRequest(request: org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            val session = if (privateMode) null else (browser?.view as? GeckoView)?.session
            if (session != null && BrowserDownloadRetry.allowBlobReplay(session, request)) {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
            return features.links.decide(request)
        }

        override fun onExternalResponse(response: org.mozilla.geckoview.WebResponse): Boolean {
            val session = if (privateMode) null else (browser?.view as? GeckoView)?.session
            if (session == null || !BrowserDownloadRetry.receiveBlobReplay(session, response)) features.download(response)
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
