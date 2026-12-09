// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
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
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ManualTabIcons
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
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.WebExtension
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference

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
            }, ::clearLibraryTabs, GeckoBrowsingDataStorage {
                !closed && (attached?.browser?.view as? GeckoView)?.session?.isOpen == true
            })
        }
    }
    private var library: BrowserLibrary? = null
    private var downloadReader: ((Uri, String) -> Unit)? = null
    private val memories = if (privateMode) null else MemoryInboxControls(activity)
    private val answers = if (privateMode) null else AttachedAskPanel(activity, ::navigate)
    private var attachedChat: AskChatTransport? = null
    private val ask = if (privateMode) null else AskControls(activity, ::finishQuestion, ::sendQuestion)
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
    private val tabsButton = button(R.string.tabs, ::openTabSwitcher).apply {
        id = R.id.tab_switcher_toggle
        minimumHeight = style.dp(48)
        minimumWidth = style.dp(48)
    }
    private val closePopup = button(R.string.close_popup) { popups.lastOrNull()?.let(::dismissPopup) }
    private val address = EditText(activity).apply {
        id = R.id.browser_address
        setHint(if (privateMode) R.string.address_hint else R.string.ask_address_hint)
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
    private var lastForegroundTabId: String? = null
    private var closed = false

    private val addressFocusChanged = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        if (new === address) {
            updateAddressActions()
        } else if (old === address || (ask != null && old?.parent === ask.actions)) {
            historyControls?.hideSuggestions()
            // A keyboard or accessibility click can focus the Ask button before its listener runs.
            if (ask == null || new?.parent !== ask.actions) {
                ask?.hide()
                refreshAddress()
            }
        }
    }

    data class SelectedTab(val id: String, val address: String)

    /** Read the current selection on a user-initiated handoff. Pop-ups and private pages stay local. */
    fun selectedPersonalTab(): SelectedTab? {
        if (privateMode || switcherOpen) return null
        val page = attached ?: return null
        return SelectedTab(page.tabId ?: return null, page.location ?: return null)
    }

    /** The phone supplies the transport for an already-attached owner-visible chat on the UI thread. */
    fun setAttachedAskChat(chat: AskChatTransport?) {
        if (privateMode || closed) return
        attachedChat = chat
        answers?.attach(chat)
        ask?.setAttached(chat != null)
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

    /** Open the same personal Library used by the browser menu. */
    fun openLibrary(page: LibraryPage) {
        val store = history ?: return
        if (closed) return
        clearAddressFocus()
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
        val panes = FrameLayout(activity).apply {
            addView(browserChrome, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(switcher, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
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
            addView(pageTitle)
            addView(viewport, LayoutParams(MATCH_PARENT, 0, 1f))
            addView(fullscreenControls)
            extraControls.forEach(::addView)
            addView(findSlot)
            answers?.view?.let(::addView)
            historyControls?.suggestionsView?.let(::addView)
            ask?.actions?.let(::addView)
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(address, LayoutParams(0, WRAP_CONTENT, 1f))
                addView(tabsButton)
                addView(closePopup)
                addView(button(R.string.page_menu) { openMenu(this) })
            })
        }
        closePopup.visibility = GONE
        change { tabs.initialize() }
        if (restoreFailed) showNotice(R.string.tab_restore_failed)
    }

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
            clearAddressFocus()
            pageMenu?.dismiss()
            attached?.tabId?.let { id ->
                change { tabs.touch(id) }
                libraryTabTimes?.noteUse(id)
            }
        }
        switcherOpen = true
        syncViews()
        pages.values.forEach { it.loadFavicon() }
    }

    fun onBackPressed(): Boolean {
        if (closed || privateLocked) return false
        if (fullscreenPage != null) {
            leaveFullscreen()
            return true
        }
        popups.lastOrNull()?.let { dismissPopup(it); return true }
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
        return false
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
        val count = snapshot.tabs.size
        val countLabel = resources.getQuantityString(R.plurals.tab_count, count, count)
        tabsButton.text = countLabel
        tabsButton.contentDescription = countLabel
        prunePages()
        if (snapshot.selected == null) switcherOpen = true
        if (switcherOpen) {
            // Keep the current SurfaceView attached while the switcher's opaque layer covers it.
            // Accessibility and autofill cannot enter the covered browser.
            browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            browserChrome.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            switcher.show()
            switcher.refresh()
        } else {
            switcher.hide()
            browserChrome.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
            browserChrome.importantForAutofill = if (privateMode) IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            else IMPORTANT_FOR_AUTOFILL_AUTO
            browserChrome.visibility = VISIBLE
            val selected = snapshot.tabs.firstOrNull { it.id == snapshot.selected }
            val page = popups.lastOrNull() ?: selected?.let { tab ->
                pages.getOrPut(tab.id) { Page(tab.id, tab.address ?: startPage, tab.title) }
            }
            if (page != null) showPage(page)
        }
        updateUndo()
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
        undoBar.visibility = if (pending != null && fullscreenPage == null && !pictureInPicture) {
            undoMessage.setText(pending.label)
            VISIBLE
        } else GONE
    }

    internal fun currentPrivateSystemOwner(): ManualPageFeatures? = attached?.takeIf {
        privateMode && !closed && !privateLocked && !switcherOpen && !it.released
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
        switcher.hide()
        detachPage(retainOwner)
        clearAddressFocus()
        address.text.clear()
        pageTitle.text = ""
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

    private fun showPage(page: Page) {
        if (attached !== page) {
            capturePreview(attached)
            attached?.cancelOwnerInteraction()
            leaveFullscreen()
            hideFind()
            clearAddressFocus()
            viewport.removeAllViews()
            attached = page
            if (!privateMode && page.tabId != null) {
                val previous = lastForegroundTabId
                if (previous != null && previous != page.tabId) libraryTabTimes?.noteUse(page.tabId)
                lastForegroundTabId = page.tabId
            }
            renderPage(page)
        }
        val popupVisible = popups.isNotEmpty()
        tabsButton.visibility = if (popupVisible) GONE else VISIBLE
        closePopup.visibility = if (popupVisible) VISIBLE else GONE
        if (privateMode) onSystemOwnerReady()
    }

    private fun renderPage(page: Page) {
        val browser = page.browser ?: page.open()
        if (browser != null) {
            viewport.addView(browser.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (page.tabId != null) startFaviconReader()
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
        if (!address.hasFocus() || closed || privateLocked || switcherOpen || fullscreenPage != null || pictureInPicture) return
        val text = address.text.toString()
        historyControls?.suggest(text)
        ask?.update(addressBarInput(text))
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
        if (privateLocked || switcherOpen) return
        val target = webAddress(location)?.toASCIIString() ?: return
        vacantPrivateId = null
        attached?.tabId?.let { id ->
            change { tabs.touch(id) }
            libraryTabTimes?.noteUse(id)
        }
        address.error = null
        hideFind()
        clearAddressFocus()
        attached?.cancelOwnerInteraction()
        attached?.let { page ->
            page.invalidatePreview()
            page.navigateTo(target)
            if (page.browser == null) {
                viewport.removeAllViews()
                renderPage(page)
            }
        }
    }

    private fun editingAddress() = address.hasFocus() || ask?.actions?.hasFocus() == true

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
        pageMenu?.dismiss()
        PopupMenu(activity, anchor).apply {
            pageMenu = this
            setOnDismissListener { if (pageMenu === this) pageMenu = null }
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
                if (menu.size() > 0) show() else pageMenu = null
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
        if (privateMode || closed || switcherOpen) return null
        val page = attached ?: return null
        return (page.location ?: return null) to page.title
    }

    private fun downloadContext(address: String): GeckoSession? {
        if (privateMode || closed) return null
        val origin = downloadOrigin(address) ?: return null
        val active = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        return (listOfNotNull(attached) + pages.values + popups).asSequence()
            .filter { (it.tabId == null || it.tabId in active) && it.location?.let(::downloadOrigin) == origin }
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
                pages[replacement.id] = Page(replacement.id, "about:blank")
            }
            syncViews()
        }
        return removing.size
    }

    private fun generateCurrentPdf(address: String, finished: (Result<InputStream>) -> Unit) {
        val normalized = webAddress(address)?.toASCIIString()
        val active = tabs.snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id)
        val page = (listOfNotNull(attached) + pages.values).firstOrNull {
            (it.tabId == null || it.tabId in active) && normalized != null && it.location == normalized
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
                else if (closed || !session.isOpen || page.location != normalized || page.navigationRevision != revision) {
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
        if (closed || privateLocked || switcherOpen || attached !== opener || !activity.hasWindowFocus()) return null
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
            for (index in 0 until browserChrome.childCount) {
                val child = browserChrome.getChildAt(index)
                if (child === viewport || child === fullscreenControls) continue
                hiddenChrome.putIfAbsent(child, child.visibility)
                child.visibility = GONE
            }
        } else {
            hiddenChrome.forEach { (view, visibility) -> view.visibility = visibility }
            hiddenChrome.clear()
        }
        fullscreenControls.visibility = if (fullscreenPage != null && !pictureInPicture) VISIBLE else GONE
        if (hide) notices.visibility = GONE
        updateUndo()
        requestApplyInsets()
    }

    private fun updateTitle(page: Page) {
        if (privateLocked) return
        if (!privateMode) activity.title = page.title
        pageTitle.text = page.title
    }

    private fun showNotice(message: Int) {
        if (closed || privateLocked) return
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
        store?.close()
    }

    private inner class Page(
        val tabId: String? = null,
        private var initialAddress: String = startPage,
        initialTitle: String = "",
    ) : BrowserPage.Events {
        val features = ManualPageFeatures(
            activity, privateMode,
            sourceSession = downloadOwner.let { owner -> { address -> owner.get()?.downloadContext(address) } },
        ) {
            !closed && !privateLocked && !switcherOpen && attached === this
        }
        private val media = TabMediaDelegate(features.media) { engine ->
            if (!privateMode) MediaPlaybackService.clear(engine)
        }
        override val promptDelegate get() = features.prompts
        override val permissionDelegate get() = features.permissions
        override val mediaSessionDelegate get() = media
        var browser: BrowserPage? = null
        private val visits = history?.let { store ->
            HistoryVisits(store) { if (!closed) showNotice(R.string.history_unavailable) }
        }
        var title: String = initialTitle.ifBlank { resources.getString(R.string.tab_loading) }
        var location: String? = null
            private set
        var navigationRevision = 0L
            private set
        private val tabActivity = LibraryTabActivity { tabId?.let { libraryTabTimes?.noteUse(it) } }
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

        fun navigateTo(target: String) {
            val live = browser
            if (live != null) {
                live.navigate(target)
            } else {
                // Keep the submitted address when retrying after a runtime startup failure.
                initialAddress = target
                location = target
                tabId?.let { rememberMetadata { tabs.remember(it, target) } }
                if (attached === this) refreshAddress()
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
            if (icon == null) iconConnection?.read()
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

        fun open(): BrowserPage? = try {
            val page = if (privateMode) {
                profiles.openPrivate(activity, initialAddress, this)
            } else {
                profiles.openPersonal(activity, initialAddress, this)
            }
            page.also {
                browser = it
                configureAutofill(it)
                bindFavicon()
            }
        } catch (_: IllegalStateException) {
            null
        } catch (_: IOException) {
            null
        }

        override fun onTitle(title: String) {
            this.title = title
            visits?.onTitle(title)
            if (attached === this) updateTitle(this)
            if (privateLocked || released) return
            rememberTitle()
            if (switcherOpen) switcher.refresh()
        }

        private fun rememberTitle() {
            val id = tabId ?: return
            val address = location
            if (store != null && address != startPage && (address == null || store.addressFor(address) == null)) return
            rememberMetadata { tabs.rememberTitle(id, title) }
        }

        override fun onLocation(location: String) {
            val address = geckoWebAddress(location)?.toASCIIString()
            val changed = this.location != address
            this.location = address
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
                refreshAddress()
            }
            if (tabId != null && location != "about:blank") {
                // Keep the live address for Undo and Recently closed. The persistence boundary
                // projects unsafe addresses out of both active and closed snapshots before disk.
                rememberMetadata { tabs.remember(tabId, address) }
            }
            if (switcherOpen) switcher.refresh()
        }

        override fun onPageStart(location: String) {
            navigationRevision++
            if (privateMode) cancelOwnerInteraction()
            clearFavicon()
            painted = false
            visits?.onPageStart(location)
        }

        override fun onPageStop(success: Boolean) {
            if (!released && !retainedForUndo) tabActivity.loaded(success, location != null)
            visits?.onPageStop(success)
            painted = success
            if (!success || released || privateLocked) return
            rememberTitle()
            loadFavicon()
            if (switcherOpen) handler.postDelayed({ capturePreview(this) }, 180L)
        }

        override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            if (privateLocked) return GeckoResult.fromValue(AllowOrDeny.DENY)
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
            if (privateLocked || switcherOpen || attached !== this) {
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

        override fun newTab() {
            vacantPrivateId = null
            if (this@ManualTabView.change { tabs.open() }) closeSwitcher()
        }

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
                title = page?.title?.takeUnless { it == resources.getString(R.string.tab_loading) || it.isBlank() }
                    ?: tab.title.takeIf { it.isNotBlank() }
                    ?: hostname
                    ?: resources.getString(R.string.new_tab),
                host = hostname,
                preview = page?.preview.takeIf { canRenderThumbnails() },
                favicon = page?.icon ?: address?.let { faviconCache.get(it) },
                badge = if (privateMode) null else badgeProvider?.badgeFor(tab.id),
            )
        }

        private fun addressFor(tab: ManualTab): String? =
            pages[tab.id]?.location ?: tab.address ?: webAddress(startPage)?.toASCIIString()
    }

    companion object {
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
