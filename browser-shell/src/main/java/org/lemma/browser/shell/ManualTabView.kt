// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.BidiFormatter
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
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
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.CameraCaptureProvider
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HistoryControls
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.HistoryVisits
import org.lemma.browser.shell.history.historyAddress
import org.lemma.browser.shell.memory.KeptMemorySink
import org.lemma.browser.shell.memory.MemoryInboxControls
import org.mozilla.geckoview.BasicSelectionActionDelegate
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.GeckoSession.ProgressDelegate.SecurityInformation
import org.mozilla.geckoview.GeckoSession.SelectionActionDelegate
import org.mozilla.geckoview.GeckoSession.SelectionActionDelegate.Selection
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.WebExtension
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.text.DateFormat
import java.util.concurrent.Executors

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
    private var tabs = ManualTabs(
        restored = try {
            store?.load()
        } catch (_: IOException) {
            restoreFailed = true
            null
        },
        retainLastTab = !privateMode,
        save = { before, after -> store?.save(before, after) },
        now = System::currentTimeMillis,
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
    /** Register owner-supplied menu capabilities on the main thread. */
    val menuHost = MenuHost()
    val menuRegistry = MenuRegistry(menuHost)
    private var menuSheet: BrowserMenuSheet? = null
    private var selectionToolbar: HorizontalScrollView? = null
    private var activeSelection: Selection? = null
    private var bookmarkEdit: AlertDialog? = null
    private var bookmarkSnackbar: View? = null
    private val privateMenuImages = mutableSetOf<File>()
    private var mediaControls: MenuMediaControls? = null
    private var audioPicture: Pair<Page, View>? = null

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

    fun onPictureInPictureModeChanged(enabled: Boolean) {
        pictureInPicture = enabled
        if (enabled) {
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
        registerMenuActions()
        if (privateMode) menuHost.backToWorkspace = { activity.finish() }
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
                setOnClickListener { openMenu() }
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
        showPage(pages.getOrPut(selected.id) {
            // A private launch can carry a URL from the context menu in the other process.
            Page(selected.id, selected.address ?: startPage, checkInitialAttachment = privateMode && selected.address == null)
        })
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
            attached?.invalidateMenuActions()
            attached?.dismissEditorSelection()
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
        attached?.invalidateMenuActions()
        hideFind()
        clearAddressFocus()
        attached?.features?.unselect()
        attached?.navigateOwner(target)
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

    private fun registerMenuActions() {
        registerMenuAction(MenuIds.Forward) { page, _ ->
            if (page.canGoForward) {
                page.invalidateMenuActions()
                hideFind()
                page.session?.goForward()
            }
        }
        registerMenuAction(MenuIds.Bookmark, { _, context ->
            history != null && context.url?.let(::historyAddress) != null
        }) { page, context ->
            val saved = context.bookmarkSaved
            if (saved != null) context.url?.let { setBookmark(page, it, context.title.orEmpty(), !saved) }
        }
        registerMenuAction(MenuIds.DownloadPage, { _, context -> context.url != null }) { page, _ ->
            downloadPage(PageStamp(page))
        }
        registerMenuAction(MenuIds.SiteInformation, { _, context -> context.url != null }) { page, _ ->
            showSiteInformation(page)
        }
        registerMenuAction(MenuIds.Reload) { page, _ ->
            page.invalidateMenuActions()
            hideFind()
            page.browser?.reload()
        }
        registerMenuAction(MenuIds.NewTab, { _, _ -> canOpenTab() }) { _, _ -> openTab() }
        registerMenuAction(MenuIds.NewPrivateTab, { _, _ ->
            !privateMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        }) { _, _ -> openPrivate?.invoke() ?: PrivateTabsActivity.open(activity, "about:blank") }
        historyControls?.let { controls ->
            registerMenuAction(MenuIds.Bookmarks) { _, _ -> controls.showBookmarks() }
            registerMenuAction(MenuIds.History) { _, _ -> controls.showHistory() }
        }
        registerMenuAction(MenuIds.SharePage, { _, context -> context.url != null }) { _, context ->
            context.url?.let(::share)
        }
        registerMenuAction(MenuIds.FindInPage) { page, _ -> page.browser?.let(::showFind) }
        registerMenuAction(MenuIds.DesktopSite) { page, _ ->
            page.invalidateMenuActions()
            hideFind()
            page.browser?.let { it.setDesktopSite(!it.desktopSite) }
        }
        answers?.let { panel -> registerMenuAction(MenuIds.PinnedAnswers) { _, _ -> panel.showPins() } }
        memories?.let { controls -> registerMenuAction(MenuIds.BrowsingMemories) { _, _ -> controls.open() } }

        registerMenuAction(MenuIds.OpenLinkNewTab, { _, _ -> canOpenTab() }) { _, context ->
            context.linkUrl?.let(::openBackgroundTab)
        }
        registerMenuAction(MenuIds.OpenLinkPrivateTab, { _, _ ->
            if (privateMode) canOpenTab() else Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        }) { _, context ->
            context.linkUrl?.let { url ->
                if (privateMode) openTab(url, checkInitialAttachment = true) else PrivateTabsActivity.open(activity, url)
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

        registerMenuAction(MenuIds.OpenImageNewTab, { _, _ -> canOpenTab() }) { _, context ->
            context.imageUrl?.let { openTab(it, checkInitialAttachment = true) }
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
            if (mediaControls?.context?.let { menuSameMediaElement(it, context) } == true) hideMediaControls()
            else showMediaControls(PageStamp(page), context)
        }

        registerMenuAction(MenuIds.SelectionCopy, { _, _ ->
            activeSelection?.isActionAvailable(SelectionActionDelegate.ACTION_COPY) == true
        }) { _, context ->
            if (privateMode) context.quote?.let(::copyText) else activeSelection?.copy()
        }
        registerMenuAction(MenuIds.SelectionSearch, { _, _ -> canOpenTab() }) { _, context ->
            context.quote?.trim()?.take(512)?.let { search ->
                openTab(Uri.parse("https://www.google.com/search").buildUpon()
                    .appendQueryParameter("q", search).build().toString())
            }
        }
        registerMenuAction(MenuIds.SelectionShare) { _, context -> context.quote?.let(::share) }
        registerMenuAction(MenuIds.SelectionSelectAll, { _, _ ->
            activeSelection?.isActionAvailable(SelectionActionDelegate.ACTION_SELECT_ALL) == true
        }) { _, _ -> activeSelection?.selectAll() }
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

    private fun openTab(url: String? = null, checkInitialAttachment: Boolean = false) {
        if (!canOpenTab()) return
        update {
            val previous = tabs.snapshot.selected
            tabs.open()
            val next = tabs.snapshot.selected
            if (url != null && next != null && next != previous) {
                pages[next] = Page(next, url, checkInitialAttachment)
            }
        }
    }

    private fun openBackgroundTab(url: String) {
        if (!canOpenTab()) return
        if (privateMode) {
            // Private tabs live in the existing model and cannot be restored from a snapshot.
            openTab(url, checkInitialAttachment = true)
            return
        }
        val before = tabs.snapshot
        val id = java.util.UUID.randomUUID().toString()
        try {
            // Persist the insertion and unchanged selection together; a failed write changes neither.
            val next = menuPersistBackground(before, id, store?.addressFor(url), System.currentTimeMillis()) { previous, after ->
                store?.save(previous, after)
            }
            tabs = ManualTabs(
                next, retainLastTab = true, save = { previous, after -> store?.save(previous, after) },
                now = System::currentTimeMillis,
            )
            pages[id] = Page(id, url, checkInitialAttachment = true)
            renderTray(next)
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
        }
    }

    private inner class PageStamp(val page: Page) {
        private val revision = page.documentRevision

        fun isCurrent(): Boolean = !closed && !activity.isFinishing && !activity.isDestroyed &&
            !pictureInPicture && attached === page && revision == page.documentRevision && page.session?.isOpen == true
    }

    private fun openMenu() {
        val page = attached ?: return
        val stamp = PageStamp(page)
        if (!stamp.isCurrent()) return
        clearAddressFocus()
        val context = page.menuContext(MenuTarget.PAGE)
        val sheet = showActions(stamp, context, MenuHeader(R.string.browser_menu_title)) ?: return
        val url = page.location?.let(::historyAddress) ?: return
        history?.query({ bookmarks(url, Int.MAX_VALUE).any { it.address == url } }) { result ->
            if (stamp.isCurrent() && menuSheet === sheet) {
                result.onSuccess(sheet::setBookmarked)
            }
        }
    }

    private fun openContextMenu(page: Page, element: ContextElement, screenX: Int, screenY: Int, wait: Boolean = true) {
        val stamp = PageStamp(page)
        if (!stamp.isCurrent() || !activity.hasWindowFocus()) return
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
        val actions = menuRegistry.actions(context)
        val switchStates = mapOf(
            MenuIds.DesktopSite to (stamp.page.browser?.desktopSite == true),
            MenuIds.MediaLoop to stamp.page.isLooping(context),
            MenuIds.MediaShowControls to (mediaControls?.context?.let { menuSameMediaElement(it, context) } == true),
        )
        result.setActions(actions, switchStates, stamp.page.canGoForward) { action ->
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
        if (!stamp.isCurrent() || menuSheet != null || !activity.hasWindowFocus()) return
        removeSelectionToolbar()
        activeSelection = selection
        val context = page.menuContext(MenuTarget.SELECTION).copy(quote = selection.text)
        val actions = menuRegistry.actions(context)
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
        actions.forEach { action ->
            controls.addView(menuButton(activity, action.label) {
                if (activeSelection === selection && stamp.isCurrent()) {
                    val performed = menuRegistry.perform(action.id, context)
                    if (performed && action.id != MenuIds.SelectionSelectAll && activeSelection === selection) {
                        removeSelectionToolbar(clear = true)
                    }
                }
            })
        }
        toolbar.addView(controls)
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
                addView(menuButton(activity, resources.getString(R.string.browser_media_close_controls), ::hideMediaControls))
            })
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

    private fun showSiteInformation(page: Page) {
        val url = page.location ?: return
        val origin = webAddress(url) ?: return
        val information = page.security?.takeIf { security ->
            val site = security.origin?.let(::webAddress) ?: return@takeIf false
            site.scheme.equals(origin.scheme, ignoreCase = true) && site.host.equals(origin.host, ignoreCase = true) &&
                menuPort(site) == menuPort(origin)
        }
        val sheet = showSheet(MenuHeader(R.string.browser_site_information, null, url), PageStamp(page)) ?: return
        if (information?.isSecure == true && !information.isException) {
            sheet.addInformation(resources.getString(R.string.browser_connection_secure))
            information.certificate?.let { certificate ->
                sheet.addInformation(resources.getString(R.string.browser_certificate_issuer, certificate.issuerX500Principal.name))
                sheet.addInformation(resources.getString(R.string.browser_certificate_expiry, DateFormat.getDateInstance().format(certificate.notAfter)))
            }
        } else {
            sheet.addInformation(resources.getString(R.string.browser_connection_unverified))
        }
    }

    private fun setBookmark(page: Page, url: String, title: String, save: Boolean) {
        val store = history ?: return
        val target = historyAddress(url) ?: return
        val stamp = PageStamp(page)
        store.query({
            if (save) {
                bookmark(Bookmark(target, title.take(512), System.currentTimeMillis()))
            } else removeBookmark(target)
            save
        }) { result ->
            if (!stamp.isCurrent()) return@query
            result.fold(
                { saved -> if (saved) showBookmarkSnackbar(stamp, target, title) else showNotice(R.string.browser_bookmark_removed) },
                { showNotice(R.string.history_unavailable) },
            )
        }
    }

    private fun showBookmarkSnackbar(stamp: PageStamp, url: String, title: String) {
        hideBookmarkSnackbar()
        val snackbar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = menuBackground(activity, R.color.browser_menu_surface, 16, border = true)
            elevation = menuDp(activity, 6).toFloat()
            setPadding(menuDp(activity, 16), menuDp(activity, 4), menuDp(activity, 4), menuDp(activity, 4))
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            addView(menuText(activity, resources.getString(R.string.browser_bookmark_saved), 16), LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menuButton(activity, resources.getString(R.string.browser_bookmark_edit)) {
                hideBookmarkSnackbar()
                if (stamp.isCurrent()) editBookmark(stamp, url, title)
            })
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

    private fun editBookmark(stamp: PageStamp, url: String, title: String) {
        val store = history ?: return
        val editor = EditText(activity).apply {
            setText(title.take(512))
            setHint(R.string.browser_bookmark_title)
            setSingleLine()
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.browser_edit_bookmark)
            .setView(editor)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                if (stamp.isCurrent()) {
                    val newTitle = editor.text.toString().trim().take(512)
                    store.query({
                        bookmarks(url, Int.MAX_VALUE).firstOrNull { it.address == url }?.let { existing ->
                            bookmark(Bookmark(url, newTitle, existing.savedAt))
                        }
                    }) { result ->
                        if (result.isFailure && stamp.isCurrent()) showNotice(R.string.history_unavailable)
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
            if (input != null && stamp.isCurrent()) {
                offerMenuDownload(stamp, WebResponse.Builder(url)
                    .header("Content-Type", "application/pdf")
                    .header("Content-Disposition", "attachment; filename=page.pdf")
                    .body(input).build())
            } else BrowserDownloads.discard(input)
        }, {
            if (stamp.isCurrent()) showNotice(R.string.browser_download_failed)
        })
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
            if (publicImage) awaitMenuOwnerFocus(stamp, { openTab(imageSearchUrl(provider, image)) }, {})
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
        popup.installMenuDelegates()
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
        page.invalidateMenuActions()
        page.dismissEditorSelection()
        if (attached === page) {
            leaveFullscreen()
            hideFind()
            viewport.removeAllViews()
            attached = null
        }
        page.removeMenuDelegates()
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
        dismissMenuSurfaces()
        privateMenuImages.forEach(::deleteMenuImage)
        privateMenuImages.clear()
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

    override fun onDetachedFromWindow() {
        attached?.invalidateMenuActions()
        attached?.dismissEditorSelection()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) attached?.invalidateMenuActions()
    }

    private inner class Page(
        val tabId: String? = null,
        initialAddress: String = startPage,
        private var checkInitialAttachment: Boolean = false,
    ) : BrowserPage.Events {
        val features = ManualPageFeatures(activity, privateMode) { !closed && attached === this }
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
        val session: GeckoSession? get() = (browser?.view as? GeckoView)?.session
        var documentRevision = 0L
            private set
        var loading = false
            private set
        private var loadingInitialDocument = false
        var canGoForward = false
            private set
        var security: SecurityInformation? = null
            private set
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
        private var menuInstalling = false
        private var menuBridgeFinished = false
        private val menuPorts = mutableSetOf<WebExtension.Port>()
        private val menuTargets = mutableMapOf<WebExtension.Port, MenuEngineTarget>()
        private val menuClaims = MenuGestureClaims<WebExtension.Port>()
        private val menuRequests = mutableMapOf<Long, Pair<WebExtension.Port, (JSONObject) -> Boolean>>()
        private var menuRequestId = 0L
        var menuTarget: MenuEngineTarget? = null
        var contextPending: (() -> Unit)? = null
        private var pipTarget: String? = null
        private var pipElementConfirmed = false
        private val initialNavigation = MenuInitialNavigation(if (tabId != null) initialAddress else null)

        fun navigateOwner(url: String) {
            if (!menuBridgeFinished) initialNavigation.queue(url)
            else {
                initialNavigation.supersede()
                browser?.navigate(url)
            }
        }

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
            }, 31_000)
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

        private fun installMenuBridge(ready: () -> Unit = { initialNavigation.take()?.let { browser?.navigate(it) } }) {
            val engine = session?.takeIf { it.isOpen } ?: run { ready(); return }
            if (menuExtension != null || menuInstalling) { ready(); return }
            menuInstalling = true
            ensureMenuExtension(engine).accept({ extension ->
                menuInstalling = false
                if (closed || session !== engine || !engine.isOpen || extension == null) return@accept
                menuBridgeFinished = true
                menuExtension = extension
                engine.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
                    override fun onConnect(port: WebExtension.Port) {
                        val sender = port.sender
                        if (sender.session !== engine || sender.webExtension.id != MENU_EXTENSION_ID ||
                            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
                            safeMenuUrl(sender.url) == null || closed) {
                            port.disconnect()
                            return
                        }
                        menuPorts += port
                        port.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                if (port !in menuPorts || closed) return
                                val text = message as? String ?: return
                                if (text.length > 360_000) return
                                val data = runCatching { JSONObject(text) }.getOrNull() ?: return
                                when (data.optString("type")) {
                                    "context" -> updateMenuTarget(port, data, contextEvent = true)
                                    "reply" -> {
                                        val request = data.optLong("request", -1)
                                        val pending = menuRequests[request]?.takeIf { it.first === port } ?: return
                                        if (pending.second(data)) menuRequests.remove(request)
                                    }
                                }
                            }
                            override fun onDisconnect(port: WebExtension.Port) {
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
                ready()
            }, {
                menuInstalling = false
                menuBridgeFinished = true
                if (!closed && session === engine) ready()
            })
        }

        fun menuContext(target: MenuTarget) = MenuContext(
            target, privateMode, url = location, title = title, mediaPage = activeMedia?.isActive == true,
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
            releaseMenuTargets()
            menuPorts.toList().forEach { it.disconnect() }
            menuPorts.clear()
            menuExtension?.let { session?.webExtensionController?.setMessageDelegate(it, null, MENU_NATIVE_APP) }
            resetMediaPlayback()
            restoreDelegates?.invoke()
            restoreDelegates = null
            editorSelection = null
        }

        fun installMenuDelegates() {
            val engine = session ?: return
            val previousContent = engine.contentDelegate
            val previousNavigation = engine.navigationDelegate
            val previousProgress = engine.progressDelegate
            val previousSelection = engine.selectionActionDelegate
            val previousMedia = engine.mediaSessionDelegate
            val content = previousContent ?: object : GeckoSession.ContentDelegate {}
            val navigation = previousNavigation ?: object : GeckoSession.NavigationDelegate {}
            val progress = previousProgress ?: object : GeckoSession.ProgressDelegate {}
            val selection = previousSelection ?: BasicSelectionActionDelegate(activity)
            val media = previousMedia ?: object : MediaSession.Delegate {}
            editorSelection = selection

            val shellContent = menuDelegate(GeckoSession.ContentDelegate::class.java, content, object : GeckoSession.ContentDelegate {
                override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: ContextElement) {
                    content.onContextMenu(session, screenX, screenY, element)
                    openContextMenu(this@Page, element, screenX, screenY)
                }

                override fun onCrash(session: GeckoSession) {
                    invalidateMenuActions()
                    content.onCrash(session)
                }

                override fun onKill(session: GeckoSession) {
                    invalidateMenuActions()
                    content.onKill(session)
                }
            })
            val shellNavigation = menuDelegate(GeckoSession.NavigationDelegate::class.java, navigation, object : GeckoSession.NavigationDelegate {
                override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                    this@Page.canGoForward = canGoForward
                    navigation.onCanGoForward(session, canGoForward)
                }
            })
            val shellProgress = menuDelegate(GeckoSession.ProgressDelegate::class.java, progress, object : GeckoSession.ProgressDelegate {
                override fun onSecurityChange(session: GeckoSession, securityInfo: SecurityInformation) {
                    security = securityInfo
                    progress.onSecurityChange(session, securityInfo)
                }
            })
            val shellSelection = menuDelegate(SelectionActionDelegate::class.java, selection, object : SelectionActionDelegate {
                override fun onShowActionRequest(session: GeckoSession, selection: Selection) {
                    if (attached !== this@Page || closed || menuSheet != null) return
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
            engine.navigationDelegate = shellNavigation
            engine.progressDelegate = shellProgress
            engine.selectionActionDelegate = shellSelection
            engine.mediaSessionDelegate = shellMedia
            restoreDelegates = {
                if (engine.contentDelegate === shellContent) engine.contentDelegate = previousContent
                if (engine.navigationDelegate === shellNavigation) engine.navigationDelegate = previousNavigation
                if (engine.progressDelegate === shellProgress) engine.progressDelegate = previousProgress
                if (engine.selectionActionDelegate === shellSelection) engine.selectionActionDelegate = previousSelection
                if (engine.mediaSessionDelegate === shellMedia) engine.mediaSessionDelegate = previousMedia
            }
        }

        fun open(): BrowserPage? = try {
            val page = if (privateMode) {
                profiles.openPrivate(activity, "about:blank", this)
            } else {
                profiles.openPersonal(activity, "about:blank", this)
            }
            page.also {
                browser = it
                configureAutofill(it)
                installMenuDelegates()
                installMenuBridge {
                    if (!closed && browser === it) initialNavigation.take()?.let(it::navigate)
                }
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
        }

        override fun onLocation(location: String) {
            val address = geckoWebAddress(location)?.toASCIIString()
            val changed = this.location != address
            this.location = address
            if (changed) {
                invalidateMenuActions()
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
            loadingInitialDocument = checkInitialAttachment && location != "about:blank"
            if (location != "about:blank") initialNavigation.observedNavigation()
            if (menuExtension == null && !menuInstalling) installMenuBridge()
            loading = true
            security = null
            resetMediaPlayback()
            invalidateMenuActions()
            visits?.onPageStart(location)
        }

        override fun onPageStop(success: Boolean) {
            loading = false
            if (success && loadingInitialDocument) checkInitialAttachment = false
            loadingInitialDocument = false
            visits?.onPageStop(success)
        }

        override fun onLoadRequest(request: org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest) =
            features.links.decide(request)

        override fun onExternalResponse(response: org.mozilla.geckoview.WebResponse): Boolean {
            if (!checkInitialAttachment) {
                features.download(response)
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
                        else features.download(WebResponse.Builder(response.uri).statusCode(response.statusCode).apply {
                            response.headers.forEach { (name, value) -> header(name, value) }
                        }.body(checked).build())
                    }
                }
            }
            return true
        }

        override fun onFullScreen(fullScreen: Boolean) {
            if (attached !== this) {
                if (fullScreen) browser?.exitFullScreen()
                return
            }
            if (fullScreen) {
                dismissMenuSurfaces()
                hideFind()
                clearAddressFocus()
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


private data class MenuHeader(val title: Int, val detail: String? = null, val url: String? = null)

private class BrowserMenuSheet(
    private val activity: Activity,
    secure: Boolean,
    header: MenuHeader,
) {
    var onDismiss: (() -> Unit)? = null
    val bookmarkState = MenuBookmarkState()
    private var expanded = false
    private var bookmark: ImageButton? = null
    private val dialog = Dialog(activity)
    private val controls = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(menuDp(activity, 12), 0, menuDp(activity, 12), menuDp(activity, 12))
    }
    private val scroll = object : ScrollView(activity) {
        private var down = 0f
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down = event.rawY
                MotionEvent.ACTION_MOVE -> if (!expanded && down - event.rawY > slop) setExpanded(true)
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        id = R.id.browser_menu_sheet
        isFillViewport = true
        addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val expand = menuButton(activity, activity.getString(R.string.browser_menu_expand)) { setExpanded(!expanded) }
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = menuBackground(activity, R.color.browser_menu_surface, 24)
        clipToOutline = true
        addView(View(activity).apply {
            background = menuBackground(activity, R.color.browser_menu_handle, 8)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(menuDp(activity, 32), menuDp(activity, 4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = menuDp(activity, 8)
        })
        addView(LinearLayout(activity).apply {
            addView(expand, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menuButton(activity, activity.getString(R.string.browser_menu_close), ::dismiss),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(body)
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.35f)
            if (secure) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val title = activity.getString(header.title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) body.accessibilityPaneTitle = title
        addHeading(title, size = 22)
        header.detail?.takeIf(String::isNotBlank)?.let { addInformation(menuDisplayText(it)) }
        header.url?.let { address ->
            addInformation(menuDisplayText(address))
            webAddress(address)?.host?.let { addInformation(menuDisplayText(it)) }
        }
    }

    fun show(): Boolean = try {
        dialog.show()
        sizeToWindow()
        true
    } catch (_: WindowManager.BadTokenException) {
        false
    }

    fun dismiss() = dialog.dismiss()

    fun setBookmarked(saved: Boolean) {
        bookmarkState.loaded(saved)
        bookmark?.apply {
            isEnabled = true
            alpha = 1f
            isSelected = saved
            setImageResource(if (saved) R.drawable.browser_menu_bookmarked else R.drawable.browser_menu_bookmark)
            val state = resources.getString(if (saved) R.string.browser_bookmark_on else R.string.browser_bookmark_off)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                stateDescription = state
            } else {
                contentDescription = resources.getString(R.string.browser_bookmark_state, resources.getString(R.string.browser_bookmark_label), state)
            }
        }
    }

    fun setActions(
        actions: List<MenuAction>,
        switchStates: Map<String, Boolean>,
        canGoForward: Boolean,
        clicked: (MenuAction) -> Unit,
    ) {
        if (actions.isEmpty()) addInformation(activity.getString(R.string.browser_menu_empty))
        actions.groupBy(MenuAction::group).forEach { (group, rows) ->
            if (group == MenuGroup.ICONS) {
                val (icons, extra) = rows.partition { icon(it.id) != null }
                if (icons.isNotEmpty()) addIconRow(icons, canGoForward, clicked)
                extra.forEach { action -> addButton(action.label) { clicked(action) } }
            } else {
                groupTitle(group)?.let { addHeading(activity.getString(it), size = 14) }
                rows.forEach { action ->
                    val checked = switchStates[action.id]
                    if (checked != null) addSwitch(action, checked, clicked)
                    else addButton(action.label) { clicked(action) }
                }
            }
        }
    }

    fun addButton(label: String, click: () -> Unit) {
        controls.addView(menuButton(activity, label, click),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun addInformation(label: String) {
        controls.addView(menuText(activity, label, 15).apply {
            setTextColor(context.getColor(R.color.browser_menu_secondary))
            setPadding(menuDp(context, 12), menuDp(context, 4), menuDp(context, 12), menuDp(context, 6))
        })
    }

    private fun addHeading(label: String, size: Int) {
        controls.addView(menuText(activity, label, size).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(menuDp(context, 12), menuDp(context, 12), menuDp(context, 12), menuDp(context, 4))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
    }

    private fun addIconRow(rows: List<MenuAction>, canGoForward: Boolean, clicked: (MenuAction) -> Unit) {
        val icons = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumWidth = rows.size * menuDp(activity, 48)
            setPadding(0, menuDp(activity, 6), 0, menuDp(activity, 6))
            background = menuBackground(activity, R.color.browser_menu_icon_background, 16)
        }
        for (action in rows) {
            val button = ImageButton(activity).apply {
                contentDescription = action.label
                background = menuRipple(activity)
                imageTintList = ColorStateList.valueOf(context.getColor(R.color.browser_menu_accent))
                minimumWidth = menuDp(context, 48)
                minimumHeight = menuDp(context, 48)
                icon(action.id)?.let(::setImageResource)
                isFocusable = true
                setOnClickListener { clicked(action) }
                if (action.id == MenuIds.Forward) {
                    isEnabled = canGoForward
                    if (!canGoForward) alpha = 0.5f
                }
            }
            if (action.id == MenuIds.Bookmark) {
                bookmark = button
                button.isEnabled = false
                button.alpha = 0.5f
                val pending = activity.getString(R.string.browser_bookmark_loading)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) button.stateDescription = pending
                else button.contentDescription = activity.getString(R.string.browser_bookmark_state, action.label, pending)
            }
            icons.addView(button, LinearLayout.LayoutParams(0, menuDp(activity, 52), 1f))
        }
        controls.addView(HorizontalScrollView(activity).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(icons, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun icon(id: String): Int? = when (id) {
        MenuIds.Forward -> R.drawable.browser_menu_forward
        MenuIds.Bookmark -> R.drawable.browser_menu_bookmark
        MenuIds.DownloadPage -> R.drawable.browser_menu_download
        MenuIds.SiteInformation -> R.drawable.browser_menu_information
        MenuIds.Reload -> R.drawable.browser_menu_reload
        else -> null
    }

    @Suppress("UseSwitchCompatOrMaterialCode")
    private fun addSwitch(action: MenuAction, checked: Boolean, clicked: (MenuAction) -> Unit) {
        controls.addView(Switch(activity).apply {
            text = action.label
            contentDescription = action.label
            textSize = 16f
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setTextColor(context.getColor(R.color.browser_menu_text))
            background = menuRipple(context)
            minHeight = menuDp(context, 48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(menuDp(context, 12), menuDp(context, 8), menuDp(context, 12), menuDp(context, 8))
            isChecked = checked
            setOnClickListener { clicked(action) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun groupTitle(group: MenuGroup): Int? = when (group) {
        MenuGroup.TABS -> R.string.tabs
        MenuGroup.YOUR_BROWSING -> R.string.browser_menu_browsing
        MenuGroup.THIS_PAGE -> R.string.browser_menu_this_page
        MenuGroup.WITH_CLAUDE -> R.string.browser_menu_with_claude
        MenuGroup.LEMMA -> R.string.browser_menu_lemma
        MenuGroup.QUICK_DELETE -> R.string.browser_menu_quick_delete
        else -> null
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        expand.setText(if (value) R.string.browser_menu_collapse else R.string.browser_menu_expand)
        sizeToWindow()
    }

    private fun sizeToWindow() {
        val bounds = activity.window.decorView.height
        val screen = menuDp(activity, activity.resources.configuration.screenHeightDp)
        val visible = android.graphics.Rect().also(activity.window.decorView::getWindowVisibleDisplayFrame)
        // A floating dialog must fit the visible window, not the activity's edge-to-edge decor.
        // Otherwise its ScrollView measures behind system insets and its last rows cannot be reached.
        val available = listOf(bounds, screen, visible.height()).filter { it > 0 }.minOrNull() ?: screen
        dialog.window?.setLayout(MATCH_PARENT, (if (expanded) available else available / 2).coerceAtLeast(1))
    }
}

private fun menuButton(context: Context, label: String, click: () -> Unit): Button = Button(context).apply {
    text = label
    isAllCaps = false
    textSize = 16f
    setTextColor(context.getColor(R.color.browser_menu_text))
    minHeight = menuDp(context, 48)
    minWidth = menuDp(context, 48)
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    setPadding(menuDp(context, 12), menuDp(context, 8), menuDp(context, 12), menuDp(context, 8))
    background = menuRipple(context)
    setOnClickListener { click() }
}

private fun menuText(context: Context, label: String, size: Int): TextView = TextView(context).apply {
    text = label
    textSize = size.toFloat()
    setTextColor(context.getColor(R.color.browser_menu_text))
}

private fun menuDp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

private fun menuBackground(context: Context, color: Int, radius: Int, border: Boolean = false) =
    GradientDrawable().apply {
        setColor(context.getColor(color))
        cornerRadius = menuDp(context, radius).toFloat()
        if (border) setStroke(menuDp(context, 1), context.getColor(R.color.browser_menu_border))
    }

private fun menuRipple(context: Context) = RippleDrawable(
    ColorStateList.valueOf(context.getColor(R.color.browser_menu_ripple)), null,
    GradientDrawable().apply {
        setColor(Color.WHITE)
        cornerRadius = menuDp(context, 12).toFloat()
    },
)

private val menuIo by lazy { Executors.newFixedThreadPool(2) }
private val menuUi by lazy { Handler(Looper.getMainLooper()) }
private const val MAX_MENU_URL_LENGTH = 8192
private const val MAX_MENU_IMAGE_BYTES = 8 * 1024 * 1024
private const val MAX_MENU_RESOURCE_BYTES = 32 * 1024 * 1024
private const val MENU_EXTENSION_ID = "owner-menu@lemma.invalid"
private const val MENU_NATIVE_APP = "lemma.owner_menu"
private val menuExtensions = java.util.WeakHashMap<GeckoRuntime, GeckoResult<WebExtension>>()

private fun ensureMenuExtension(session: GeckoSession): GeckoResult<WebExtension> = try {
    // Gecko 145 exposes no public session-runtime accessor. Use only this pinned, R8-kept library method;
    // getDefault() would create a different runtime and lose the foreground tab's profile boundary.
    val method = GeckoSession::class.java.getDeclaredMethod("getRuntime").apply { isAccessible = true }
    val runtime = method.invoke(session) as GeckoRuntime
    menuExtensions.getOrPut(runtime) {
        // Resource IDs also keep these packaged files when the host enables resource shrinking.
        intArrayOf(R.raw.manifest, R.raw.menu_schema, R.raw.menu_api, R.raw.menu_background, R.raw.menu_bridge, R.raw.menu_child)
        val controller = runtime.webExtensionController
        controller.ensureBuiltIn("resource://android/res/raw/", MENU_EXTENSION_ID).then { extension ->
            val installed = checkNotNull(extension)
            if (installed.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(installed)
            else controller.setAllowedInPrivateBrowsing(installed, true)
        }
    }
} catch (failure: Exception) {
    GeckoResult.fromException(failure)
}

private data class MenuEngineTarget(
    val port: WebExtension.Port,
    val revision: Long,
    val observedAt: Long,
    val token: String,
    val type: String,
    val source: String,
    val link: String,
    val linkText: String,
    val elementId: String,
    val screenX: Int,
    val screenY: Int,
    val sourceKind: MenuMediaSource,
    val position: Double?,
    val playing: Boolean,
    val seekable: Boolean,
    val loop: Boolean,
    val live: Boolean,
) {
    fun matches(element: ContextElement): Boolean {
        val kind = when (element.type) {
            ContextElement.TYPE_IMAGE -> "image"
            ContextElement.TYPE_VIDEO -> "video"
            ContextElement.TYPE_AUDIO -> "audio"
            else -> "link"
        }
        fun canonical(value: String) = safeMenuUrl(value) ?: value
        // Gecko's context delegate uses displaySpec; the DOM actor uses canonical href/currentSrc.
        return type == kind && canonical(link) == canonical(element.linkUri.orEmpty()) &&
            (canonical(source) == canonical(element.srcUri.orEmpty()) || source.startsWith("blob:") && element.srcUri.isNullOrBlank())
    }

    companion object {
        fun read(port: WebExtension.Port, revision: Long, data: JSONObject, previous: MenuEngineTarget?): MenuEngineTarget? {
            val token = data.optString("token").takeIf { it.length in 8..100 } ?: return null
            val old = previous?.takeIf { it.token == token && it.revision == revision }
            val type = data.optString("type").takeIf { it in setOf("audio", "video", "image", "link") }
                ?: data.optString("targetType").takeIf { it in setOf("audio", "video", "image", "link") }
                ?: old?.type ?: return null
            val source = data.optString("source", old?.source.orEmpty()).takeIf { it.length <= MAX_MENU_URL_LENGTH } ?: return null
            val link = data.optString("link", old?.link.orEmpty()).takeIf { it.length <= MAX_MENU_URL_LENGTH } ?: return null
            val kind = runCatching { MenuMediaSource.valueOf(data.optString("kind")) }.getOrDefault(MenuMediaSource.UNKNOWN)
            return MenuEngineTarget(port, revision, old?.observedAt ?: SystemClock.elapsedRealtime(), token, type, source, link,
                data.optString("linkText", old?.linkText.orEmpty()).take(65_536), data.optString("elementId", old?.elementId.orEmpty()).take(100),
                data.optInt("screenX", old?.screenX ?: 0), data.optInt("screenY", old?.screenY ?: 0), kind,
                data.optDouble("position", Double.NaN).takeIf { it.isFinite() && it >= 0 }, data.optBoolean("playing"),
                data.optBoolean("seekable"), data.optBoolean("loop"), data.optBoolean("live", true))
        }
    }
}

private fun safeMenuUrl(address: String?): String? =
    address?.takeIf { it.length <= MAX_MENU_URL_LENGTH }?.let(::geckoWebAddress)?.toASCIIString()
        ?.takeIf { it.length <= MAX_MENU_URL_LENGTH }

private fun menuDisplayText(value: String): String = BidiFormatter.getInstance().unicodeWrap(
    value.take(512).filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() },
)

private fun menuPort(origin: URI): Int = origin.port.takeIf { it >= 0 }
    ?: if (origin.scheme.equals("https", ignoreCase = true)) 443 else 80

/** Stage a bounded raster for Android's clipboard or share chooser. */
private fun stageMenuImage(context: Context, response: WebResponse): File {
    val data = (response.body ?: throw IOException("Missing image")).use { input ->
        if (response.headers["Content-Type"]?.startsWith("image/", ignoreCase = true) != true) {
            throw IOException("The resource is not an image")
        }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_MENU_IMAGE_BYTES) throw IOException("Image is too large")
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Image format is unavailable")
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2
    val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: throw IOException("Could not decode image")
    return try {
        val file = CameraCaptureProvider.create(context)
        try {
            file.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) throw IOException("Could not encode image")
            }
            file
        } catch (error: Exception) {
            deleteMenuImage(file)
            throw error
        }
    } finally {
        bitmap.recycle()
    }
}

private fun deleteMenuImage(file: File) {
    runCatching { file.delete() }
}

private fun isPublicImageAddress(source: URI): Boolean {
    val host = source.host.lowercase().trimEnd('.')
    return source.scheme.equals("https", ignoreCase = true) && source.rawQuery == null &&
        source.rawFragment == null && source.port in listOf(-1, 443) && host.any { it.isLetter() } &&
        '.' in host && ':' !in host && !host.endsWith(".local") && !host.endsWith(".localhost") &&
        !host.endsWith(".internal") && !host.endsWith(".onion")
}

private fun imageSearchUrl(provider: MenuImageSearchProvider, image: String): String {
    val (url, parameter) = when (provider) {
        MenuImageSearchProvider.GOOGLE_LENS -> "https://lens.google.com/uploadbyurl" to "url"
        MenuImageSearchProvider.BING -> "https://www.bing.com/images/searchbyimage?cbir=sbi" to "imgurl"
        MenuImageSearchProvider.TINEYE -> "https://tineye.com/search" to "url"
        MenuImageSearchProvider.YANDEX -> "https://yandex.com/images/search?rpt=imageview" to "url"
    }
    return Uri.parse(url).buildUpon().appendQueryParameter(parameter, image).build().toString()
}

// B30_MENU_MODEL_BEGIN

/** Kotlin `by` does not forward Java interface default methods. Preserve every engine callback. */
internal fun <T : Any> menuDelegate(type: Class<T>, original: T, overrides: T): T {
    val implementations = overrides.javaClass.declaredMethods.filterNot { it.isSynthetic }
    return checkNotNull(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
        when {
            method.name == "equals" && method.parameterTypes.contentEquals(arrayOf(Any::class.java)) -> proxy === args?.firstOrNull()
            method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
            else -> {
                val replacement = implementations.firstOrNull { it.name == method.name && it.parameterTypes.contentEquals(method.parameterTypes) }
                try {
                    if (replacement != null) {
                        replacement.isAccessible = true
                        replacement.invoke(overrides, *(args ?: emptyArray()))
                    } else method.invoke(original, *(args ?: emptyArray()))
                } catch (error: java.lang.reflect.InvocationTargetException) {
                    throw error.targetException
                }
            }
        }
    }))
}

internal class MenuBookmarkState {
    var saved: Boolean? = null
        private set
    fun loaded(value: Boolean) { saved = value }
    fun requestedValue(): Boolean? = saved?.not()
}

/** A context event can open one sheet; subsequent state replies cannot rearm that gesture. */
internal class MenuGestureClaims<T> {
    private data class Claim(val token: String, var consumed: Boolean = false)
    private val current = mutableMapOf<T, Claim>()

    fun observe(source: T, token: String) {
        if (current[source]?.token != token) current[source] = Claim(token)
    }

    fun acceptsUpdate(source: T, token: String) = current[source]?.token == token
    fun canOpen(source: T, token: String) = current[source]?.let { it.token == token && !it.consumed } == true

    fun consume(source: T, token: String) {
        current[source]?.takeIf { it.token == token }?.consumed = true
    }

    fun forget(source: T) { current.remove(source) }
    fun clear() = current.clear()
}

internal class MenuInitialNavigation(private var address: String?) {
    private var ownerQueued = false
    fun queue(value: String) { address = value; ownerQueued = true }
    fun observedNavigation() { if (!ownerQueued) supersede() }
    fun supersede() { address = null; ownerQueued = false }
    fun take(): String? = address.also { supersede() }
}

internal class MenuFocusHandoff(
    private val deadline: Long, private val accepted: () -> Unit, private val cancelled: () -> Unit,
) {
    private var finished = false
    /** True means the request has settled; it must not be retried or executed a second time. */
    fun advance(current: Boolean, focused: Boolean, now: Long): Boolean {
        if (finished) return true
        if (!current || now >= deadline) { finished = true; cancelled() }
        else if (focused) { finished = true; accepted() }
        return finished
    }
}

internal fun menuSameMediaElement(first: MenuContext, second: MenuContext): Boolean =
    !first.mediaElementId.isNullOrBlank() && first.mediaElementId == second.mediaElementId && first.url == second.url

internal fun menuBackgroundSnapshot(before: TabSnapshot, id: String, address: String?, openedAt: Long): TabSnapshot {
    require(before.tabs.none { it.id == id } && before.tabs.size < MAX_TABS)
    val items = before.tabs.toMutableList()
    val selectedIndex = items.indexOfFirst { it.id == before.selected }
    items.add(maxOf(selectedIndex + 1, items.count(ManualTab::pinned)), ManualTab(id, address, lastTouchedAt = openedAt))
    return before.copy(revision = Math.addExact(before.revision, 1), tabs = items)
}

internal fun menuPersistBackground(
    before: TabSnapshot, id: String, address: String?, openedAt: Long, save: (TabSnapshot, TabSnapshot) -> Unit,
): TabSnapshot = menuBackgroundSnapshot(before, id, address, openedAt).also { save(before, it) }

internal fun menuCanEnterPictureInPicture(
    requested: String?, current: String?, elementFullscreen: Boolean, pageFullscreen: Boolean, currentPage: Boolean,
): Boolean = requested != null && requested == current && elementFullscreen && pageFullscreen && currentPage

/** No file is opened until the bounded prefix proves an allowed non-media resource. */
internal class MenuDownloadBuffer(
    private val url: String, private val mime: String, private val image: Boolean,
    private val open: () -> java.io.OutputStream,
) : AutoCloseable {
    private val prefix = java.io.ByteArrayOutputStream()
    private var sink: java.io.OutputStream? = null
    private var size = 0L
    private var failed = false

    fun write(bytes: ByteArray) {
        if (failed) throw java.io.IOException("Transfer rejected")
        size += bytes.size
        if (size > (if (image) 8 else 32) * 1024L * 1024L) {
            failed = true
            throw java.io.IOException("Transfer too large")
        }
        val output = sink
        if (output != null) output.write(bytes)
        else {
            prefix.write(bytes)
            if (prefix.size() >= 512) acceptPrefix()
        }
    }

    private fun acceptPrefix() {
        val buffered = prefix.toByteArray()
        if (!menuDownloadAllowed(url, mime, buffered.copyOf(minOf(buffered.size, 512)), image)) {
            failed = true
            prefix.reset()
            throw java.io.IOException("Unsupported or unverified media response")
        }
        val output = open()
        sink = output
        output.write(buffered)
        prefix.reset()
    }

    fun finish(): Boolean {
        if (failed || size == 0L) return false
        if (sink == null) acceptPrefix()
        sink?.flush()
        return true
    }

    override fun close() { prefix.reset(); sink?.close(); sink = null }
}

/** Context downloads do not double as an unverified media-save path. The regular download prompt still owns saving. */
internal fun menuDownloadAllowed(url: String, mime: String, prefix: ByteArray, image: Boolean): Boolean {
    if (!url.isMenuWebAddress() || prefix.isEmpty()) return false
    val type = mime.substringBefore(';').trim().lowercase()
    val path = parseMenuUri(url)?.path.orEmpty().lowercase()
    val text = prefix.toString(Charsets.ISO_8859_1)
    val start = text.removePrefix("\u00ef\u00bb\u00bf").trimStart('\uFEFF', ' ', '\r', '\n', '\t')
    val avif = type == "image/avif" && prefix.size >= 12 && text.substring(4, 8) == "ftyp" &&
        text.substring(8, 12) in setOf("avif", "avis")
    val container = prefix.size >= 8 && text.substring(4, 8) in setOf("ftyp", "moov", "mdat", "styp") ||
        text.startsWith("OggS") || text.startsWith("ID3") || text.startsWith("fLaC") ||
        text.startsWith("RIFF") && text.drop(8).startsWith("WAVE") ||
        prefix.size >= 4 && prefix.take(4).map { it.toInt() and 255 } == listOf(0x1a, 0x45, 0xdf, 0xa3)
    if (container && !avif || type.startsWith("audio/") || type.startsWith("video/") ||
        MenuMediaSource.fromUrl(url, type) == MenuMediaSource.STREAM ||
        Regex("\\.(mp4|m4a|m4v|mov|webm|wav|ogg|oga|ogv|mp3|aac|flac|wma|wmv|asf)$").containsMatchIn(path) ||
        start.startsWith("#EXTM3U", true) || Regex("<(?:[a-zA-Z0-9_]+:)?MPD(?:\\s|>)").containsMatchIn(start)
    ) return false
    val raster = text.startsWith("\u0089PNG\r\n\u001a\n") || text.startsWith("\u00ff\u00d8\u00ff") ||
        text.startsWith("GIF87a") || text.startsWith("GIF89a") ||
        text.startsWith("RIFF") && text.drop(8).startsWith("WEBP") || text.startsWith("BM")
    val svg = type == "image/svg+xml" && Regex("<svg(?:\\s|>)").containsMatchIn(start)
    if (image) return type.startsWith("image/") && (raster || avif || svg)
    // Recognize a gzip export by its DEFLATE header and reserved flags, even under a generic MIME type.
    val gzip = prefix.size >= 18 && text.startsWith("\u001f\u008b\u0008") && (prefix[3].toInt() and 0xe0) == 0
    if (raster || avif || svg || gzip || text.startsWith("%PDF-") || text.startsWith("PK\u0003\u0004")) return true
    // Unknown opaque binary is withheld, including mislabeled/protected containers.
    return (type.startsWith("text/") || type in setOf("application/json", "application/xml", "image/svg+xml", "application/octet-stream")) &&
        prefix.none { (it.toInt() and 255) < 32 && it.toInt() !in listOf(9, 10, 13) }
}

/** Peek in memory, then replay the prefix unchanged to the existing owner-confirmed save flow. */
internal fun menuCheckedDownloadBody(url: String, mime: String, input: java.io.InputStream): java.io.InputStream = try {
    val prefix = ByteArray(512)
    var size = 0
    while (size < prefix.size) {
        val count = input.read(prefix, size, prefix.size - size)
        if (count < 0) break
        if (count == 0) throw java.io.IOException("No download progress")
        size += count
    }
    val bytes = prefix.copyOf(size)
    if (!menuDownloadAllowed(url, mime, bytes, false)) throw java.io.IOException("Unverified media attachment")
    java.io.SequenceInputStream(java.io.ByteArrayInputStream(bytes), input)
} catch (failure: Exception) {
    runCatching { input.close() }
    throw failure
}

internal fun menuMediaTargetMatches(source: String?, fullscreenSource: String?, verifiedDocument: String?): Boolean =
    !source.isNullOrBlank() && source == (fullscreenSource ?: verifiedDocument)

internal fun menuMediaLoopDelayMillis(position: Double, duration: Double, rate: Double): Long? {
    if (!duration.isFinite() || duration <= 0 || !position.isFinite() || position < 0 || !rate.isFinite() || rate <= 0) {
        return null
    }
    val totalMillis = duration / rate * 1000.0
    val remainingMillis = (duration - position) / rate * 1000.0
    if (!totalMillis.isFinite() || remainingMillis >= Long.MAX_VALUE.toDouble()) return null
    // Submit the seek shortly before the media session signals an inactive end of playback.
    val leadMillis = minOf(75.0, totalMillis * 0.05)
    return (remainingMillis - leadMillis).coerceAtLeast(0.0).toLong()
}

/** The source of a menu request. Addresses and text contained in the context are page data. */
enum class MenuTarget { PAGE, LINK, IMAGE, MEDIA, SELECTION }

enum class MenuGroup {
    ICONS, TABS, YOUR_BROWSING, THIS_PAGE, WITH_CLAUDE, LEMMA, WORKSPACE, QUICK_DELETE, CONTEXT, SELECTION,
}

enum class MenuMediaKind { AUDIO, VIDEO }

enum class MenuMediaSource {
    DIRECT_FILE, STREAM, PROTECTED, UNKNOWN;

    internal fun canCopyAddress(address: String?): Boolean =
        this == DIRECT_FILE && fromUrl(address, isVerifiedDirectFile = true) == DIRECT_FILE

    companion object {
        private val streamExtensions = setOf("m3u", "m3u8", "mpd", "m4s", "cmfa", "cmfv", "ts", "ism", "isml")
        private val streamTypes = setOf(
            "application/dash+xml", "application/vnd.apple.mpegurl", "application/vnd.ms-sstr+xml",
            "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl", "video/mp2t",
        )

        /** Direct-file access requires verified source metadata. A suffix or MIME type alone leaves it unknown. */
        fun fromUrl(
            url: String?,
            mimeType: String? = null,
            isProtected: Boolean = false,
            isVerifiedDirectFile: Boolean = false,
        ): MenuMediaSource {
            if (isProtected) return PROTECTED
            val uri = parseMenuUri(url) ?: return UNKNOWN
            val scheme = uri.scheme?.lowercase()
            val extension = uri.path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase()
            val type = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (scheme == "blob" || scheme == "mediasource" || scheme == "rtsp" || scheme == "rtmp" ||
                extension in streamExtensions || type in streamTypes
            ) return STREAM

            val directType = type.isEmpty() || type.startsWith("audio/") || type.startsWith("video/") ||
                type == "application/octet-stream" || type == "application/ogg"
            return if (isVerifiedDirectFile && uri.isMenuWebAddress() && directType) DIRECT_FILE else UNKNOWN
        }
    }
}

enum class MenuImageSearchProvider(val label: String) {
    GOOGLE_LENS("Google Lens"), BING("Bing"), TINEYE("TinEye"), YANDEX("Yandex");

    companion object {
        fun ordered(defaultProvider: MenuImageSearchProvider = GOOGLE_LENS): List<MenuImageSearchProvider> =
            listOf(defaultProvider) + entries.filter { it != defaultProvider }
    }
}

data class MenuContext(
    val target: MenuTarget,
    val isPrivate: Boolean,
    val url: String? = null,
    val title: String? = null,
    val linkUrl: String? = null,
    val linkText: String? = null,
    val imageUrl: String? = null,
    val mediaUrl: String? = null,
    val mediaSource: MenuMediaSource = MenuMediaSource.UNKNOWN,
    val quote: String? = null,
    val mediaPage: Boolean = false,
    val mediaPositionSeconds: Double? = null,
    val mediaKind: MenuMediaKind? = null,
    val bookmarkSaved: Boolean? = null,
    val targetToken: String? = null,
    val mediaElementId: String? = null,
)

/** The entire payload for Make a card and Highlight. */
data class MenuQuote(val quote: String, val url: String, val title: String)

enum class MenuAskIntent { ASK, EXPLAIN, DEFINE }

data class MenuAskRequest(val context: MenuContext, val intent: MenuAskIntent)

data class MenuMiniBrowserRequest(val context: MenuContext, val preview: Boolean)

/** Host callbacks belong to the owner UI thread. Set a callback to null to withdraw its rows. */
class MenuHost {
    var makeCard: ((MenuQuote) -> Unit)? = null
    var highlight: ((MenuQuote) -> Unit)? = null
    var saveToLemma: ((MenuContext) -> Unit)? = null
    var openInMiniBrowser: ((MenuMiniBrowserRequest) -> Unit)? = null
    var askAbout: ((MenuAskRequest) -> Unit)? = null
    var saveOptions: ((MenuContext) -> Unit)? = null
    var findImageSource: ((MenuContext) -> Unit)? = null
    var researchThis: ((MenuContext) -> Unit)? = null
    var watchWithClaude: ((MenuContext) -> Unit)? = null
    var letClaudeDrive: ((MenuContext) -> Unit)? = null
    var whatClaudeSaw: ((MenuContext) -> Unit)? = null
    var backToWorkspace: ((MenuContext) -> Unit)? = null

    /** The owner can supply verified media metadata when the engine identifies the source. */
    var classifyMedia: ((MenuContext) -> MenuMediaSource)? = null
    var defaultImageSearch: MenuImageSearchProvider = MenuImageSearchProvider.GOOGLE_LENS

    /** Receives the requested time range in minutes. The host owns data selection and confirmation. */
    var clearData: ((minutes: Int) -> Unit)? = null
}

data class MenuAction(
    val id: String,
    val group: MenuGroup,
    val label: String,
    val visible: (MenuContext) -> Boolean = { true },
    val handler: (MenuContext) -> Unit,
)

/** Stable IDs for the slots reserved by the browser menu. */
object MenuIds {
    const val Forward = "page.forward"
    const val Bookmark = "page.bookmark"
    const val DownloadPage = "page.download"
    const val SiteInformation = "page.site-information"
    const val Reload = "page.reload"
    const val NewTab = "tab.new"
    const val NewPrivateTab = "tab.private"
    const val OpenPageInMiniBrowser = "tab.mini"
    const val Bookmarks = "browsing.bookmarks"
    const val History = "browsing.history"
    const val Downloads = "browsing.downloads"
    const val ReadingList = "browsing.reading-list"
    const val RecentTabs = "browsing.recent-tabs"
    const val SharePage = "page.share"
    const val FindInPage = "page.find"
    const val PageTranslate = "page.translate"
    const val PageListen = "page.listen"
    const val ReaderView = "page.reader-view"
    const val Zoom = "page.zoom"
    const val DesktopSite = "page.desktop-site"
    const val Print = "page.print"
    const val AddToHomeScreen = "page.add-to-home-screen"
    const val OpenInApp = "page.open-in-app"
    const val AskAboutPage = "page.ask"
    const val DrawToAsk = "page.draw-to-ask"
    const val ResearchThis = "page.research"
    const val WatchWithClaude = "page.watch"
    const val LetClaudeDrive = "page.drive"
    const val PageSaveOptions = "page.save-options"
    const val WhatClaudeSaw = "page.what-claude-saw"
    const val PinnedAnswers = "lemma.pinned-answers"
    const val BrowsingMemories = "lemma.browsing-memories"
    const val DriveTasks = "lemma.drive-tasks"
    const val Settings = "lemma.settings"
    const val BackToWorkspace = "lemma.back-to-workspace"
    const val QuickDelete = "browsing.quick-delete"
    const val OpenLinkNewTab = "link.new-tab"
    const val OpenLinkInGroup = "link.new-tab-in-group"
    const val OpenLinkPrivateTab = "link.private-tab"
    const val OpenLinkInMiniBrowser = "link.mini"
    const val PreviewLink = "link.preview"
    const val CopyLink = "link.copy"
    const val CopyLinkText = "link.copy-text"
    const val ShareLink = "link.share"
    const val DownloadLink = "link.download"
    const val AskAboutLink = "link.ask"
    const val AddToReadingList = "link.add-to-reading-list"
    const val OpenImageNewTab = "image.new-tab"
    const val DownloadImage = "image.download"
    const val CopyImage = "image.copy"
    const val ShareImage = "image.share"
    const val SearchImage = "image.search"
    const val AskAboutImage = "image.ask"
    const val FindImageSource = "image.find-source"
    const val SaveToLemma = "image.save-to-lemma"
    const val MediaPictureInPicture = "media.picture-in-picture"
    const val AskAboutMoment = "media.ask-moment"
    const val MediaSaveMoment = "media.save-moment"
    const val MediaSaveOptions = "media.save-options"
    const val MediaCopyAddress = "media.copy-address"
    const val MediaLoop = "media.loop"
    const val MediaShowControls = "media.show-controls"
    const val SelectionCopy = "selection.copy"
    const val SelectionSearch = "selection.search"
    const val SelectionAsk = "selection.ask"
    const val SelectionExplain = "selection.explain"
    const val SelectionTranslate = "selection.translate"
    const val SelectionDefine = "selection.define"
    const val Highlight = "selection.highlight"
    const val MakeCard = "selection.make-card"
    const val SelectionShare = "selection.share"
    const val SelectionSelectAll = "selection.select-all"
}

/** Builds ordered rows from current owner capabilities and checks them again before dispatch. */
class MenuRegistry(val host: MenuHost = MenuHost()) {
    private val handlers = mutableMapOf<String, MenuBinding>()
    private val extensions = linkedMapOf<String, MenuExtension>()

    /** Supply a handler for a reserved slot that is not backed by a typed MenuHost callback. */
    fun register(id: String, visible: (MenuContext) -> Boolean = { true }, handler: (MenuContext) -> Unit) {
        val slot = knownMenuSlots[id]
        require(slot != null && slot.hook == null) { "Use a registered slot ID or its MenuHost callback: $id" }
        handlers[id] = MenuBinding(visible, handler)
    }

    /** Add a row after the reserved rows in the given group. Extensions are personal by default. */
    fun register(target: MenuTarget, action: MenuAction, privateAllowed: Boolean = false) {
        require(action.id.isNotBlank() && action.id !in knownMenuSlots) { "Invalid extension ID: ${action.id}" }
        require(menuSlots.getValue(target).any { it.group == action.group }) { "Invalid group for $target" }
        val privateGroup = target != MenuTarget.PAGE || action.group in privatePageGroups
        extensions[action.id] = MenuExtension(
            target,
            MenuSlot(action.id, action.group, action.label, privateAllowed && privateGroup, visible = action.visible),
        )
        handlers[action.id] = MenuBinding({ true }, action.handler)
    }

    fun unregister(id: String) {
        handlers.remove(id)
        extensions.remove(id)
    }

    fun actions(context: MenuContext): List<MenuAction> = slots(context.target).mapNotNull { slot ->
        if (resolve(slot, context) == null) return@mapNotNull null
        val group = if (context.isPrivate && slot.id == MenuIds.BackToWorkspace) MenuGroup.WORKSPACE else slot.group
        MenuAction(slot.id, group, slot.label, { isAvailable(slot.id, it) }) { perform(slot.id, it) }
    }

    fun isAvailable(id: String, context: MenuContext): Boolean =
        slots(context.target).firstOrNull { it.id == id }?.let { resolve(it, context) } != null

    fun perform(id: String, context: MenuContext): Boolean {
        val slot = slots(context.target).firstOrNull { it.id == id } ?: return false
        val handler = resolve(slot, context) ?: return false
        handler()
        return true
    }

    private fun slots(target: MenuTarget): List<MenuSlot> {
        val reserved = menuSlots.getValue(target)
        val added = extensions.values.filter { it.target == target }
        if (added.isEmpty()) return reserved
        return reserved.groupBy(MenuSlot::group).flatMap { (group, rows) ->
            rows + added.map(MenuExtension::slot).filter { it.group == group }
        }
    }

    private fun resolve(slot: MenuSlot, context: MenuContext): (() -> Unit)? {
        if ((context.isPrivate && !slot.privateAllowed) || !slot.visible(context)) return null
        slot.hook?.let { return host.resolve(it, context) }
        val binding = handlers[slot.id]?.takeIf { it.visible(context) } ?: return null
        return { binding.handler(context) }
    }
}

private data class MenuBinding(val visible: (MenuContext) -> Boolean, val handler: (MenuContext) -> Unit)

private data class MenuExtension(val target: MenuTarget, val slot: MenuSlot)

private data class MenuSlot(
    val id: String,
    val group: MenuGroup,
    val label: String,
    val privateAllowed: Boolean,
    val hook: MenuHook? = null,
    val visible: (MenuContext) -> Boolean = { true },
)

private enum class MenuHook {
    MAKE_CARD, HIGHLIGHT, SAVE_TO_LEMMA, OPEN_MINI, PREVIEW, ASK, EXPLAIN, DEFINE, SAVE_OPTIONS,
    FIND_IMAGE_SOURCE, RESEARCH, WATCH, DRIVE, WHAT_CLAUDE_SAW, BACK_TO_WORKSPACE, CLEAR_DATA,
}

private fun MenuHost.resolve(hook: MenuHook, context: MenuContext): (() -> Unit)? = when (hook) {
    MenuHook.MAKE_CARD -> makeCard?.bind(context.toQuote())
    MenuHook.HIGHLIGHT -> highlight?.bind(context.toQuote())
    MenuHook.SAVE_TO_LEMMA -> saveToLemma?.bind(context)
    MenuHook.OPEN_MINI -> openInMiniBrowser?.bind(MenuMiniBrowserRequest(context, preview = false))
    MenuHook.PREVIEW -> openInMiniBrowser?.bind(MenuMiniBrowserRequest(context, preview = true))
    MenuHook.ASK -> askAbout?.bind(MenuAskRequest(context, MenuAskIntent.ASK))
    MenuHook.EXPLAIN -> askAbout?.bind(MenuAskRequest(context, MenuAskIntent.EXPLAIN))
    MenuHook.DEFINE -> askAbout?.bind(MenuAskRequest(context, MenuAskIntent.DEFINE))
    MenuHook.SAVE_OPTIONS -> saveOptions?.bind(context)
    MenuHook.FIND_IMAGE_SOURCE -> findImageSource?.bind(context)
    MenuHook.RESEARCH -> researchThis?.bind(context)
    MenuHook.WATCH -> watchWithClaude?.bind(context)
    MenuHook.DRIVE -> letClaudeDrive?.bind(context)
    MenuHook.WHAT_CLAUDE_SAW -> whatClaudeSaw?.bind(context)
    MenuHook.BACK_TO_WORKSPACE -> backToWorkspace?.bind(context)
    MenuHook.CLEAR_DATA -> clearData?.bind(15)
}

private fun <Payload : Any> ((Payload) -> Unit).bind(payload: Payload?): (() -> Unit)? =
    payload?.let { { this(it) } }

private fun MenuContext.toQuote(): MenuQuote? {
    val text = quote?.takeUnless { it.isBlank() } ?: return null
    val address = url?.takeUnless { it.isBlank() } ?: return null
    return MenuQuote(text, address, title.orEmpty())
}

private fun parseMenuUri(url: String?): java.net.URI? = try {
    if (url.isNullOrBlank()) null else java.net.URI(url)
} catch (_: java.net.URISyntaxException) {
    null
}

private fun String?.isMenuWebAddress(): Boolean = parseMenuUri(this)?.isMenuWebAddress() == true

private fun java.net.URI.isMenuWebAddress(): Boolean =
    (scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)) &&
        !host.isNullOrBlank() && rawUserInfo == null

private class MenuSection(
    private val group: MenuGroup,
    private val privateAllowed: Boolean,
    private val rows: MutableList<MenuSlot>,
) {
    fun row(
        id: String,
        label: String,
        privateAllowed: Boolean = this.privateAllowed,
        hook: MenuHook? = null,
        visible: (MenuContext) -> Boolean = { true },
    ) {
        rows += MenuSlot(id, group, label, privateAllowed, hook, visible)
    }
}

private fun menuGroup(
    group: MenuGroup,
    privateAllowed: Boolean = true,
    rows: MenuSection.() -> Unit,
): List<MenuSlot> = buildList { MenuSection(group, privateAllowed, this).rows() }

private val privatePageGroups = setOf(MenuGroup.ICONS, MenuGroup.TABS, MenuGroup.THIS_PAGE)

private val menuSlots = mapOf(
    MenuTarget.PAGE to (
        menuGroup(MenuGroup.ICONS) {
            row(MenuIds.Forward, "Forward")
            row(MenuIds.Bookmark, "Bookmark")
            row(MenuIds.DownloadPage, "Download page")
            row(MenuIds.SiteInformation, "Site information")
            row(MenuIds.Reload, "Reload")
        } + menuGroup(MenuGroup.TABS) {
            row(MenuIds.NewTab, "New tab")
            row(MenuIds.NewPrivateTab, "New private tab")
            row(MenuIds.OpenPageInMiniBrowser, "Open in mini browser", privateAllowed = false, hook = MenuHook.OPEN_MINI) {
                it.url.isMenuWebAddress()
            }
        } + menuGroup(MenuGroup.YOUR_BROWSING, privateAllowed = false) {
            row(MenuIds.Bookmarks, "Bookmarks")
            row(MenuIds.History, "History")
            row(MenuIds.Downloads, "Downloads")
            row(MenuIds.ReadingList, "Reading list")
            row(MenuIds.RecentTabs, "Recent tabs")
        } + menuGroup(MenuGroup.THIS_PAGE) {
            row(MenuIds.SharePage, "Share…")
            row(MenuIds.FindInPage, "Find in page")
            row(MenuIds.PageTranslate, "Translate…")
            row(MenuIds.PageListen, "Listen to this page")
            row(MenuIds.ReaderView, "Reader view")
            row(MenuIds.Zoom, "Zoom")
            row(MenuIds.DesktopSite, "Desktop site")
            row(MenuIds.Print, "Print or save as PDF")
            row(MenuIds.AddToHomeScreen, "Add to Home screen", privateAllowed = false)
            row(MenuIds.OpenInApp, "Open in app")
        } + menuGroup(MenuGroup.WITH_CLAUDE, privateAllowed = false) {
            row(MenuIds.AskAboutPage, "Ask about this page", hook = MenuHook.ASK)
            row(MenuIds.DrawToAsk, "Draw to ask")
            row(MenuIds.ResearchThis, "Research this", hook = MenuHook.RESEARCH)
            row(MenuIds.WatchWithClaude, "Watch with Claude", hook = MenuHook.WATCH)
            row(MenuIds.LetClaudeDrive, "Let Claude drive", hook = MenuHook.DRIVE)
            row(MenuIds.PageSaveOptions, "Save options…", hook = MenuHook.SAVE_OPTIONS) { it.mediaPage }
            row(MenuIds.WhatClaudeSaw, "What Claude saw", hook = MenuHook.WHAT_CLAUDE_SAW)
        } + menuGroup(MenuGroup.LEMMA, privateAllowed = false) {
            row(MenuIds.PinnedAnswers, "Pinned answers")
            row(MenuIds.BrowsingMemories, "Browsing memories")
            row(MenuIds.DriveTasks, "Drive tasks")
            row(MenuIds.Settings, "Settings")
            row(MenuIds.BackToWorkspace, "Back to workspace", privateAllowed = true, hook = MenuHook.BACK_TO_WORKSPACE)
        } + menuGroup(MenuGroup.QUICK_DELETE, privateAllowed = false) {
            row(MenuIds.QuickDelete, "Last 15 minutes", hook = MenuHook.CLEAR_DATA)
        }
    ),
    MenuTarget.LINK to menuGroup(MenuGroup.CONTEXT) {
        row(MenuIds.OpenLinkNewTab, "Open in new tab") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkInGroup, "Open in new tab in group") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkPrivateTab, "Open in private tab") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkInMiniBrowser, "Open in mini browser", privateAllowed = false, hook = MenuHook.OPEN_MINI) {
            it.linkUrl.isMenuWebAddress()
        }
        row(MenuIds.PreviewLink, "Preview", privateAllowed = false, hook = MenuHook.PREVIEW) { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.CopyLink, "Copy link") { !it.linkUrl.isNullOrBlank() }
        row(MenuIds.CopyLinkText, "Copy link text") { !it.linkText.isNullOrBlank() }
        row(MenuIds.ShareLink, "Share link") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.DownloadLink, "Download link") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.AskAboutLink, "Ask about this link", privateAllowed = false, hook = MenuHook.ASK) {
            it.linkUrl.isMenuWebAddress()
        }
        row(MenuIds.AddToReadingList, "Add to Reading list", privateAllowed = false) { it.linkUrl.isMenuWebAddress() }
    },
    MenuTarget.IMAGE to menuGroup(MenuGroup.CONTEXT) {
        row(MenuIds.OpenImageNewTab, "Open image in new tab") { it.imageUrl.isMenuWebAddress() }
        row(MenuIds.DownloadImage, "Download image") { it.imageUrl.isMenuWebAddress() }
        row(MenuIds.CopyImage, "Copy image") { !it.imageUrl.isNullOrBlank() }
        row(MenuIds.ShareImage, "Share image") { !it.imageUrl.isNullOrBlank() }
        row(MenuIds.SearchImage, "Search with…") { it.imageUrl.isMenuWebAddress() }
        row(MenuIds.AskAboutImage, "Ask about this image", privateAllowed = false, hook = MenuHook.ASK) {
            it.imageUrl.isMenuWebAddress()
        }
        row(MenuIds.FindImageSource, "Find where this image comes from", privateAllowed = false, hook = MenuHook.FIND_IMAGE_SOURCE) {
            it.imageUrl.isMenuWebAddress()
        }
        row(MenuIds.SaveToLemma, "Save to Lemma", privateAllowed = false, hook = MenuHook.SAVE_TO_LEMMA) {
            !it.imageUrl.isNullOrBlank()
        }
    },
    MenuTarget.MEDIA to menuGroup(MenuGroup.CONTEXT) {
        row(MenuIds.MediaPictureInPicture, "Picture-in-picture")
        row(MenuIds.AskAboutMoment, "Ask about this moment", privateAllowed = false, hook = MenuHook.ASK)
        row(MenuIds.MediaSaveMoment, "Save this moment", privateAllowed = false)
        row(MenuIds.MediaSaveOptions, "Save options…", privateAllowed = false, hook = MenuHook.SAVE_OPTIONS)
        row(MenuIds.MediaCopyAddress, "Copy media address") { it.mediaSource.canCopyAddress(it.mediaUrl) }
        row(MenuIds.MediaLoop, "Loop")
        row(MenuIds.MediaShowControls, "Show controls")
    },
    MenuTarget.SELECTION to menuGroup(MenuGroup.SELECTION) {
        row(MenuIds.SelectionCopy, "Copy")
        row(MenuIds.SelectionSearch, "Search") { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionAsk, "Ask", privateAllowed = false, hook = MenuHook.ASK) { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionExplain, "Explain", privateAllowed = false, hook = MenuHook.EXPLAIN) { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionTranslate, "Translate") { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionDefine, "Define", privateAllowed = false, hook = MenuHook.DEFINE) { !it.quote.isNullOrBlank() }
        row(MenuIds.Highlight, "Highlight", privateAllowed = false, hook = MenuHook.HIGHLIGHT)
        row(MenuIds.MakeCard, "Make a card", privateAllowed = false, hook = MenuHook.MAKE_CARD)
        row(MenuIds.SelectionShare, "Share") { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionSelectAll, "Select all")
    },
)

private val knownMenuSlots = menuSlots.values.flatten().associateBy(MenuSlot::id)

// B30_MENU_MODEL_END
