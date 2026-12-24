// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.annotation.TargetApi
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.companion.companionSpeechAvailable
import org.lemma.browser.shell.companion.launchCompanionSpeech
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.CompanionEntry
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.ask.companionEntry
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12SheetHead
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Chip
import org.lemma.browser.shell.chrome.v12GroupHeading
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12SheetBody
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12SlotBackground
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.webAddress

/** A modal overlay in the browser window, sharing its IME insets and Private screen protection. */
internal class OmniboxOverlay(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val preferences: BrowserChromePreferences,
    private val history: HistoryStore?,
    private val tabs: () -> List<OmniboxTab>,
    private val navigate: (String) -> Unit,
    private val selectTab: (String) -> Unit,
    private val share: (String) -> Unit,
    private val onDismiss: () -> Unit = {},
    private val askActions: View? = null,
    private val onQueryChanged: (String) -> Unit = {},
    private val reloadPage: (() -> Unit)? = null,
    private val openBrowserList: ((String) -> Unit)? = null,
) : AutoCloseable {
    private val ui = Handler(Looper.getMainLooper())
    private val engine = SuggestionEngine(
        dispatch = { action -> if (Looper.myLooper() == ui.looper) action() else ui.post { action() } },
        schedule = { delay, action ->
            val callback = Runnable { action() }
            ui.postDelayed(callback, delay)
            ({ ui.removeCallbacks(callback) })
        },
    )
    private val keyboard = activity.getSystemService(InputMethodManager::class.java)
    private val clipboard = activity.getSystemService(ClipboardManager::class.java)
    private var clip: OmniboxClipboard? = null
    private var pasteAvailable = false
    private var position = AddressBarPosition.BOTTOM
    private var chipScope = SuggestionScope.ALL
    private var hooks = OmniboxHostHooks()
    private var companion: CompanionEntry? = null
    private val openAsk: ((String) -> Unit)? get() = if (v12) null else hooks.onAsk ?: companion?.open
    private var hostProviders = emptyList<SuggestionProvider>()
    private var currentAddress: String? = null
    private var returnFocus: View? = null
    private var completion: InlineCompletion? = null
    private var suppressCompletion = false
    private var revision = 0L
    private var sections = emptyList<SuggestionSection>()
    private var untouched = true
    private var changingField = false
    private var keyboardGeneration = 0L
    private var backRegistration: AutoCloseable? = null
    private var closed = false
    private var searchPreferencesObserver: AutoCloseable? = null
    // B43 · BB83: the v12 look of the sheet, applied each time it is placed and redrawn when the look changes while open.
    private var v12 = false
    private var line: LineBar? = null
    private var lineScopes: View? = null
    private var lineWays: LineWays.Found? = null
    private var copied = false
    private val activeField get() = line?.editor ?: field
    private var lookObserver: AutoCloseable? = null
    private val platformStyles = mutableMapOf<TextView, PlatformStyle>()

    private val field = OmniboxField(activity).apply {
        id = R.id.browser_address
        setHint(R.string.omnibox_address_hint)
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        minHeight = dp(48)
        isSaveEnabled = false
        removeCompletion = ::eraseCompletion
        closeOnBack = ::dismiss
    }
    private val closeButton = button(R.id.omnibox_close, R.string.omnibox_close) { dismiss() }.apply {
        text = "\u00d7"
        contentDescription = activity.getString(R.string.omnibox_close)
    }
    private val searchIcon = ImageView(activity).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.CENTER
        visibility = View.GONE
    }
    private val clear = ImageButton(activity).apply {
        id = R.id.omnibox_clear
        contentDescription = activity.getString(R.string.omnibox_clear)
        visibility = View.GONE
        setOnClickListener {
            field.requestFocus()
            field.text?.clear()
        }
    }
    private val fieldRow = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(searchIcon)
        addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(clear)
        addView(closeButton)
    }
    private val fieldBackground: Drawable? = field.background
    private val fieldPadding = intArrayOf(field.paddingLeft, field.paddingTop, field.paddingRight, field.paddingBottom)
    private val fieldTextSize = field.textSize
    private val fieldColors = field.textColors
    private val fieldHintColors = field.hintTextColors
    private val fieldTypeface: Typeface? = field.typeface
    private val askStatus = TextView(activity).apply {
        id = R.id.omnibox_ask_status
        textSize = 14f
        setPadding(dp(16), dp(4), dp(16), dp(4))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }

    private val paste = button(R.id.omnibox_paste_and_go, R.string.omnibox_paste_and_go) {
        val text = (clipboard?.readOmniboxClipboard(explicitPaste = true) as? OmniboxClipboard.Text)?.value ?: return@button
        submit(submitOmnibox(OmniboxQuery(text, SuggestionScope.ALL, scopedByPrefix = false)))
    }
    private val copy = button(R.id.omnibox_copy_link, R.string.omnibox_copy_link, ::copyLink)
    private val shareAction = button(R.id.omnibox_share, R.string.omnibox_share) {
        currentAddress?.let { address ->
            dismiss()
            share(address)
        }
    }
    private val edit = button(R.id.omnibox_edit_url, R.string.omnibox_edit_url) {
        currentAddress?.let { address ->
            chipScope = SuggestionScope.ALL
            untouched = true
            field.requestFocus()
            setField(address, address.length)
            refresh(address, allowInline = false)
        }
    }
    private val voice = button(R.id.omnibox_voice, R.string.omnibox_voice) { hooks.onVoiceSearch?.let(::openHook) }
    private val image = button(R.id.omnibox_search_image, R.string.omnibox_search_image) { hooks.onSearchImage?.let(::openHook) }
    private val reload = button(R.id.omnibox_reload, R.string.reload_page) {
        dismiss()
        reloadPage?.invoke()
    }.apply { visibility = View.GONE }
    private val actionButtons = listOf(reload, paste, copy, shareAction, edit, voice, image)
    private val editButtons = LinearLayout(activity).apply { actionButtons.forEach(::addView) }
    private val editActions = scrollRow(R.id.omnibox_edit_actions, editButtons)
    private val v12EditActions = OmniboxActionFlow(activity, activity.v12Px(V12Omnibox.CHIP_GAP)).apply {
        id = R.id.omnibox_edit_actions
        setPaddingRelative(activity.v12Px(8), 0, activity.v12Px(8), 0)
    }

    private val chips = linkedMapOf(
        SuggestionScope.ALL to scopeButton(SuggestionScope.ALL, R.id.omnibox_scope_all, R.string.omnibox_all),
        SuggestionScope.TABS to scopeButton(SuggestionScope.TABS, R.id.omnibox_scope_tabs, R.string.omnibox_tabs),
        SuggestionScope.BOOKMARKS to scopeButton(SuggestionScope.BOOKMARKS, R.id.omnibox_scope_bookmarks, R.string.omnibox_bookmarks),
        SuggestionScope.HISTORY to scopeButton(SuggestionScope.HISTORY, R.id.omnibox_scope_history, R.string.omnibox_history),
        SuggestionScope.LEMMA to scopeButton(SuggestionScope.LEMMA, R.id.omnibox_scope_lemma, R.string.omnibox_lemma),
        SuggestionScope.MONEY to scopeButton(SuggestionScope.MONEY, R.id.omnibox_scope_money, R.string.omnibox_money),
        SuggestionScope.ASK to scopeButton(SuggestionScope.ASK, R.id.omnibox_scope_ask, R.string.omnibox_ask),
    )
    private val chipLabels = mapOf(
        SuggestionScope.ALL to R.string.omnibox_all, SuggestionScope.TABS to R.string.omnibox_tabs,
        SuggestionScope.BOOKMARKS to R.string.omnibox_bookmarks, SuggestionScope.HISTORY to R.string.omnibox_history,
        SuggestionScope.LEMMA to R.string.omnibox_lemma, SuggestionScope.MONEY to R.string.omnibox_money,
        SuggestionScope.ASK to R.string.omnibox_ask,
    )
    private val scopes = scrollRow(R.id.omnibox_scopes, LinearLayout(activity).apply { chips.values.forEach(::addView) })
    private val rows = verticalLayout().apply { id = R.id.omnibox_suggestion_rows }
    private val scrollContent = verticalLayout()
    private val results = OmniboxResults(activity).apply {
        id = R.id.omnibox_suggestions
        isFocusable = false
        addView(scrollContent, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val head = verticalLayout().apply {
        id = R.id.omnibox_v12_head
        visibility = View.GONE
    }
    private val fieldWrap = FrameLayout(activity)
    private val fieldBlock = verticalLayout().apply { addView(fieldRow) }
    private val sheet = OmniboxSheet(activity, fieldBlock, results, head).apply {
        id = R.id.omnibox_sheet
        isClickable = true
        elevation = dp(12).toFloat()
    }
    val view = FrameLayout(activity).apply {
        id = R.id.omnibox_overlay
        setTag(R.id.companion_omnibox, this@OmniboxOverlay)
        visibility = View.GONE
        setBackgroundColor(0x66000000)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) accessibilityPaneTitle = activity.getString(R.string.omnibox_pane_title)
        setOnClickListener { dismiss() }
        addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    val isShowing: Boolean get() = view.visibility == View.VISIBLE

    init {
        (listOf(closeButton, paste, copy, shareAction, edit, voice, image) + chips.values).forEach {
            platformStyles[it] = PlatformStyle(it)
        }
        lookObserver = preferences.observeChromeChanges {
            val update = {
                if (!closed && isShowing && (preferences.v12Look != v12 || preferences.lineLook != (line != null))) {
                    val text = typedText()
                    placeSheet()
                    val current = line
                    if (current != null) current.openEditor(text) else {
                        setField(text, text.length)
                        field.requestFocus()
                        showKeyboard()
                    }
                    updateControls()
                    refresh(typedText(), allowInline = false)
                }
            }
            if (Looper.myLooper() == ui.looper) update() else ui.post { update() }
        }
        field.setOnFocusChangeListener { _, _ -> if (v12) styleFieldRow(v12Palette()) }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable) = updateClear()
        })
        searchPreferencesObserver = preferences.observeSearchChanges {
            val update = { if (!closed && isShowing) refresh(typedText(), allowInline = false) }
            if (Looper.myLooper() == ui.looper) update() else ui.post { update() }
        }
        field.addTextChangedListener(object : TextWatcher {
            private var deleting = false
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) { deleting = before > count && count == 0 }
            override fun afterTextChanged(text: Editable) {
                if (changingField || !isShowing) return
                completion = null
                suppressCompletion = deleting
                untouched = false
                refresh(text.toString(), allowInline = !deleting)
            }
        })
        field.setOnEditorActionListener { _, action, event ->
            if (event == null) {
                if (action != EditorInfo.IME_ACTION_GO) return@setOnEditorActionListener false
                enter()
                true
            } else if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) enter()
                true
            } else false
        }
    }

    fun show(address: String?, position: AddressBarPosition, restoreFocus: View? = null) {
        if (closed || isShowing) return
        this.position = position
        returnFocus = restoreFocus
        currentAddress = address?.let { geckoWebAddress(it)?.toASCIIString() }
        chipScope = SuggestionScope.ALL
        untouched = true
        placeSheet()
        pasteAvailable = line == null && clipboard?.hasOmniboxPasteText() == true
        clip = if (line == null) clipboard?.readOmniboxClipboard() else null
        updateControls()
        view.visibility = View.VISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) backRegistration = registerBack()
        val initial = currentAddress.orEmpty()
        line?.let { bar ->
            val words = currentAddress?.let(preferences::searchTerms) ?: initial
            bar.openEditor(words)
            bar.editor.selectAll()
            refresh(words, allowInline = false)
            view.requestApplyInsets()
            return
        }
        setField(initial, 0, initial.length)
        field.requestFocus()
        field.setSelection(0, initial.length)
        refresh(initial, allowInline = false)
        val generation = ++keyboardGeneration
        field.post { if (generation == keyboardGeneration && isShowing && field.hasFocus()) showKeyboard() }
        view.requestApplyInsets()
    }

    fun dismiss(): Boolean {
        if (!isShowing) return false
        backRegistration?.close()
        backRegistration = null
        keyboardGeneration++
        hideKeyboard()
        view.visibility = View.GONE
        line?.closeEditor()
        lineWays = null
        engine.cancel()
        field.clearFocus()
        field.error = null
        setField("", 0)
        completion = null
        currentAddress = null
        clip = null
        pasteAvailable = false
        sections = emptyList()
        rows.removeAllViews()
        onQueryChanged("")
        onDismiss()
        if (copied) {
            copied = false
            view.lineHost()?.note(activity.getText(R.string.line_address_copied))
        }
        returnFocus?.takeIf(View::isShown)?.requestFocus()
        returnFocus = null
        return true
    }

    private fun showKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && field.windowInsetsController != null) {
            field.windowInsetsController?.show(WindowInsets.Type.ime())
        } else {
            keyboard?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && field.windowInsetsController != null) {
            field.windowInsetsController?.hide(WindowInsets.Type.ime())
        } else {
            keyboard?.hideSoftInputFromWindow(field.windowToken, 0)
        }
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun registerBack(): AutoCloseable? {
        val dispatcher = view.findOnBackInvokedDispatcher() ?: return null
        val callback = OnBackInvokedCallback { dismiss() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        return AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    override fun close() {
        closed = true
        searchPreferencesObserver?.close()
        searchPreferencesObserver = null
        lookObserver?.close()
        lookObserver = null
        dismiss()
    }

    fun setHostHooks(hooks: OmniboxHostHooks) {
        this.hooks = hooks
        if (isShowing) {
            updateControls()
            refresh(typedText(), allowInline = false)
        }
    }

    fun setCompanion(entry: CompanionEntry?) {
        if (closed || privateMode) return
        companion = entry
        askActions?.companionEntry = entry?.let { it.copy(open = { question -> openHook { it.open(question) } }) }
        if (isShowing) {
            updateControls()
            refresh(typedText(), allowInline = false)
        }
    }

    fun personalTabs(): List<OmniboxTab> = if (privateMode || closed) emptyList() else tabs().filterNot(OmniboxTab::privateMode)

    fun selectPersonalTab(id: String): Boolean {
        if (personalTabs().none { it.id == id }) return false
        selectTab(id)
        return true
    }

    fun setSuggestionProviders(providers: List<SuggestionProvider>) {
        hostProviders = if (privateMode) emptyList() else providers.filter { it.scope in HOST_SCOPES }
        if (isShowing) {
            updateControls()
            refresh(typedText(), allowInline = false)
        }
    }

    fun showAskStatus(message: Int?) {
        askStatus.text = message?.let(activity::getString).orEmpty()
        askStatus.visibility = if (message == null || privateMode || v12) View.GONE else View.VISIBLE
    }

    private fun placeSheet() {
        val top = position == AddressBarPosition.TOP
        v12 = preferences.v12Look
        if (v12) askStatus.visibility = View.GONE
        for (movable in listOf(askStatus, editActions, v12EditActions, scopes, rows, closeButton, fieldRow)) {
            (movable.parent as? ViewGroup)?.removeView(movable)
        }
        scrollContent.removeAllViews()
        head.removeAllViews()
        fieldBlock.removeAllViews()
        fieldWrap.removeAllViews()
        line = null
        lineScopes = null
        lineWays = null
        fieldBlock.setPadding(0, 0, 0, 0)
        results.placeRows = null
        results.setPadding(0, 0, 0, 0)
        if (preferences.lineLook) placeLine(top)
        else if (v12) placeV12(top) else placePlatform(top)
        sheet.place(position)
    }

    private fun placeLine(top: Boolean) {
        val ground = if (privateMode) LineFill.privateGround else LineFill.ground
        val bar = LineBar(activity)
        line = bar
        head.visibility = View.GONE
        sheet.setBackgroundColor(ground.of(activity))
        sheet.elevation = 0f
        sheet.clipToOutline = false
        view.setBackgroundColor(ground.of(activity))
        sheet.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
            if (top) Gravity.TOP else Gravity.BOTTOM)
        fieldBlock.setPadding(dp(12), 0, dp(12), dp(10))
        fieldBlock.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        scrollContent.addView(rows)
        if (!privateMode) {
            val lineChips = LinearLayout(activity)
            fun rebuildScopes(): Unit = with(lineChips) {
                removeAllViews()
                setPadding(dp(14), 0, dp(14), 0)
                for ((scope, label) in listOf(SuggestionScope.ALL to R.string.line_everything,
                    SuggestionScope.TABS to R.string.line_open_pages, SuggestionScope.BOOKMARKS to R.string.line_stars,
                    SuggestionScope.HISTORY to R.string.line_history)) {
                    val chip = LineButtons.button(activity, activity.getText(label),
                        if (scope == chipScope) LineButtons.Style.CHOSEN else LineButtons.Style.CHIP) {
                        chipScope = scope
                        lineChips.post { if (line === bar) rebuildScopes() }
                        refresh(typedText(), allowInline = false)
                    }
                    chip.id = chips.getValue(scope).id
                    addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
                }
            }
            rebuildScopes()
            companion?.camera?.let { camera ->
                scrollContent.addView(LineRows.row(activity, activity.getText(R.string.line_camera_look),
                    icon = CoreR.drawable.line_icon_qr, onTap = {
                        if (!privateMode && isShowing && line === bar && companion?.camera === camera) openHook(camera)
                    }))
            }
            lineScopes = scrollRow(R.id.omnibox_scopes, lineChips).also { scrollContent.addView(it) }
        }
        results.fromBottom = !top
        results.setPadding(0, 0, 0, dp(12))
        val mic: (() -> Unit)? = if (privateMode || !companionSpeechAvailable(activity)) null else ({
            launchCompanionSpeech(activity) { spoken ->
                if (isShowing && line === bar && !closed && !privateMode) bar.insertSpeech(spoken)
            }
        })
        bar.bind(LineBar.Model(
            ids = LineBar.Ids(R.id.browser_ask, R.id.browser_omnibox, R.id.browser_tabs, R.id.browser_menu,
                R.id.browser_site_chip, R.id.b49_profile_switch),
            private = privateMode, assistant = if (privateMode) null else view.lineHost()?.assistant,
            assistantTap = if (privateMode) null else ({
                val host = view.lineHost()
                val text = bar.editor.text.toString()
                val show = host?.onAssistant
                if (show != null || companion != null) {
                    dismiss()
                    if (show != null) show() else companion?.open?.invoke(text)
                }
            }),
            microphone = mic, copy = if (currentAddress == null) null else ::copyLink,
            typed = { value ->
                if (isShowing && line === bar) {
                    untouched = false
                    refresh(value, allowInline = false)
                }
            },
            editing = { open -> if (!open && line === bar && isShowing) dismiss() },
            dismissOnSubmit = false, submit = { enterLine(it) },
        ))
        bar.editor.id = R.id.browser_address
        bar.assistantAnchor.id = R.id.browser_ask
    }

    private fun showWays(raw: String): Boolean {
        val bar = line ?: return false
        lineWays = null
        results.placeRows = null
        val host = view.lineHost()
        val places = LineWays.provider(raw, privateMode, host?.services?.ways)
        if (places == null) {
            lineScopes?.visibility = View.VISIBLE
            bar.submission(null, true)
            return false
        }
        engine.cancel()
        val table = LineWays.table(places(), personalTabs())
        val found = checkNotNull(LineWays.find(table, raw))
        lineWays = found
        if (found.rows.isNotEmpty()) results.placeRows = rows
        lineScopes?.visibility = View.GONE
        bar.submission(activity.getText(R.string.line_open), found.opens != null)
        LinePlaces(activity, rows, ::openPlace) { text ->
            bar.editor.setText(text)
            bar.editor.setSelection(text.length)
        }.render(table, raw, found)
        return true
    }

    private fun openPlace(way: Way) {
        if (privateMode || !isShowing || line == null || view.lineHost()?.services?.ways == null) return
        val target = way.to
        when {
            target.startsWith("web:") -> openBrowserList?.let { launch -> openHook { launch(target) } }
            target.startsWith("https://") -> {
                val url = webAddress(target)?.toASCIIString() ?: return
                val browser = view.lineHost() ?: return
                openHook { browser.open(url) }
            }
            target.startsWith("/") && !target.startsWith("//") -> view.lineHost()?.services?.openWay?.let { launch ->
                openHook { launch(target) }
            }
        }
    }

    private fun enterLine(raw: String) {
        lineWays?.let { found ->
            found.opens?.let(::openPlace)
            return
        }
        if (LineWays.provider(raw, privateMode, view.lineHost()?.services?.ways) != null) {
            refresh(raw, allowInline = false)
            return
        }
        val query = if (privateMode) OmniboxQuery(raw, SuggestionScope.ALL, false) else omniboxQuery(raw, chipScope)
        submit(submitOmnibox(query, groups = sections))
    }

    private fun renderLine(updated: List<SuggestionSection>) {
        if (lineWays != null || !isShowing) return
        for (section in updated.drop(sections.size)) {
            val sectionView = verticalLayout()
            for (item in section.rows.asReversed()) {
                val icon = when (section.group) {
                    SuggestionGroup.TABS -> CoreR.drawable.line_icon_layers
                    SuggestionGroup.LIBRARY -> CoreR.drawable.line_icon_clock
                    else -> CoreR.drawable.line_icon_search
                }
                sectionView.addView(LineRows.row(activity, item.title, item.subtitle, icon,
                    onTap = { activate(item.action) }), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    marginStart = dp(20)
                    marginEnd = dp(20)
                })
            }
            rows.addView(sectionView, 0)
        }
        sections = updated
    }

    private fun placePlatform(top: Boolean) {
        head.visibility = View.GONE
        platformStyles.forEach { (view, style) -> style.restore(view) }
        actionButtons.forEach { button ->
            if (button.parent !== editButtons) {
                (button.parent as? ViewGroup)?.removeView(button)
                editButtons.addView(button)
            }
        }
        (actionButtons + chips.values).forEach { it.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT) }
        listOf(scopes, editActions).forEach { it.setPadding(0, 0, 0, 0) }
        searchIcon.visibility = View.GONE
        field.background = fieldBackground
        field.setPadding(fieldPadding[0], fieldPadding[1], fieldPadding[2], fieldPadding[3])
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, fieldTextSize)
        field.setTextColor(fieldColors)
        field.setHintTextColor(fieldHintColors)
        field.typeface = fieldTypeface
        fieldRow.background = null
        fieldRow.setPadding(0, 0, 0, 0)
        fieldRow.addView(closeButton)
        fieldBlock.addView(fieldRow)
        updateClear()
        val controlOrder = listOf(askStatus, editActions, scopes, rows)
        (if (top) controlOrder else controlOrder.asReversed()).forEach { scrollContent.addView(it) }
        results.fromBottom = !top
        view.setBackgroundColor(0x66000000)
        sheet.elevation = dp(12).toFloat()
        sheet.clipToOutline = false
        sheet.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (top) Gravity.TOP else Gravity.BOTTOM)
        sheet.background = GradientDrawable().apply {
            setColor(themeColor(android.R.attr.colorBackground, Color.WHITE))
            val r = dp(20).toFloat()
            cornerRadii = if (top) floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    /**
     * B43 · BB83 (#83): the frame's sheet. The head (grabber on a phone, "Search or enter address", Close) and the scope
     * chips stay at the top; the sections read top down; the action chips and the pill field sit at the keyboard edge.
     * Tablet and desktop show it as a dialog under the browser row, without the grabber.
     */
    // B46A: the private search sheet uses the private colour tokens, not Personal's rose accent.
    private fun v12Palette(): V12Palette = if (privateMode) V12Tokens.privatePalette(activity) else V12Tokens.palette(activity)

    private fun placeV12(top: Boolean) {
        val palette = v12Palette()
        val wide = V12Sheet.wide(activity)
        head.visibility = View.VISIBLE
        closeButton.apply {
            text = ""
            background = V12SlotIcon(activity, palette, V12Icon.CLOSE).drawable
            stateListAnimator = null
            minWidth = activity.v12Px(V12Sheet.SLOT)
            minHeight = activity.v12Px(V12Sheet.SLOT)
            setPadding(0, 0, 0, 0)
        }
        head.addView(V12SheetHead(activity, palette, activity.getString(R.string.omnibox_v12_title),
            activity.getString(R.string.omnibox_close), grabber = !top && !wide, onClose = { dismiss() }, closeView = closeButton))
        head.addView(scopes)
        val gap = activity.v12Px(V12Omnibox.CHIP_GAP)
        chips.values.forEach { it.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap } }
        V12Omnibox.actions.forEach { (id, icon) ->
            actionButtons.firstOrNull { it.id == id }?.let {
                it.v12Chip(palette, on = false, icon = icon)
                it.minWidth = activity.v12Px(48)
                it.minimumWidth = activity.v12Px(48)
                it.minHeight = activity.v12Px(48)
                it.minimumHeight = activity.v12Px(48)
                if (it.parent !== v12EditActions) {
                    (it.parent as? ViewGroup)?.removeView(it)
                    v12EditActions.addView(it, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }
            }
        }
        // B47 base: Reload leads the v12 address actions (B46 Part D).
        if (reload.parent !== v12EditActions) {
            (reload.parent as? ViewGroup)?.removeView(reload)
            v12EditActions.addView(reload, 0, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        reload.v12Chip(palette, on = false, icon = V12Icon.RELOAD)
        reload.minimumHeight = dp(48)
        reload.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
        listOf(scopes, editActions).forEach { it.setPaddingRelative(activity.v12Px(8), 0, activity.v12Px(8), 0) }
        styleChips(palette)
        searchIcon.setImageDrawable(V12IconDrawable(activity, V12Icon.SEARCH, palette.muted, activity.v12Px(V12Omnibox.FIELD_ICON)))
        searchIcon.visibility = View.VISIBLE
        clear.setImageDrawable(V12IconDrawable(activity, V12Icon.CLOSE, palette.muted, activity.v12Px(V12Omnibox.FIELD_ICON)))
        clear.background = v12SlotBackground(palette)
        clear.minimumWidth = activity.v12Px(V12Sheet.SLOT)
        clear.minimumHeight = activity.v12Px(V12Sheet.SLOT)
        clear.setPadding(0, 0, 0, 0)
        field.background = null
        field.setPadding(activity.v12Px(10), 0, activity.v12Px(4), 0)
        field.v12Text(palette.text, V12Omnibox.FIELD_SP, 500)
        field.setHintTextColor(palette.muted)
        searchIcon.layoutParams = LinearLayout.LayoutParams(activity.v12Px(V12Omnibox.FIELD_ICON), activity.v12Px(V12Omnibox.FIELD_ICON))
        fieldRow.setPaddingRelative(activity.v12Px(14), 0, activity.v12Px(2), 0)
        styleFieldRow(palette)
        updateClear()
        val inset = activity.v12Px(V12Omnibox.FIELD_INSET)
        fieldWrap.setPadding(inset, activity.v12Px(8), inset, activity.v12Px(8))
        fieldWrap.addView(fieldRow, FrameLayout.LayoutParams(MATCH_PARENT, activity.v12Px(V12Omnibox.FIELD)))
        askStatus.setTextColor(palette.muted)
        val actionBlock = verticalLayout().apply {
            if (!top) addView(v12Hairline(activity, palette))
            addView(askStatus)
            addView(v12EditActions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (top) {
            fieldBlock.addView(fieldWrap)
            fieldBlock.addView(actionBlock)
        } else {
            fieldBlock.addView(actionBlock)
            fieldBlock.addView(fieldWrap)
        }
        scrollContent.addView(rows)
        results.fromBottom = false
        view.setBackgroundColor(V12Sheet.scrim(V12Sheet.night(activity)))
        val width = if (wide) minOf(activity.v12Px(V12Sheet.DIALOG_WIDTH),
            activity.resources.displayMetrics.widthPixels - 2 * activity.v12Px(V12Sheet.DIALOG_MARGIN)) else MATCH_PARENT
        sheet.layoutParams = FrameLayout.LayoutParams(width, WRAP_CONTENT,
            (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL).apply {
            if (wide) topMargin = activity.v12Px(V12Sheet.DIALOG_MARGIN)
        }
        sheet.v12SheetBody(palette, wide, anchoredTop = top)
    }

    /** The scope chips: one outlined row; the current chip in accent-soft ("All on"); TalkBack "<label> suggestions". */
    private fun styleChips(palette: V12Palette) {
        val allOn = activity.getString(R.string.omnibox_v12_all_on)
        chips.forEach { (scope, button) ->
            val label = activity.getString(chipLabels.getValue(scope))
            button.backgroundTintList = null
            button.text = V12Omnibox.chipLabel(scope, label, button.isSelected, allOn)
            button.v12Chip(palette, on = button.isSelected)
            button.contentDescription = activity.getString(R.string.omnibox_v12_chip_name, label)
        }
    }

    /** The 48 pill: sunken fill, and the 2 accent ring while the field has focus. */
    private fun styleFieldRow(palette: V12Palette) {
        fieldRow.background = GradientDrawable().apply {
            cornerRadius = activity.v12Px(V12Omnibox.FIELD / 2).toFloat()
            setColor(palette.sunken)
            if (field.hasFocus()) setStroke(activity.v12Px(V12Omnibox.FIELD_RING), palette.accent)
        }
    }

    private fun updateClear() {
        clear.visibility = if (v12 && !field.text.isNullOrEmpty()) View.VISIBLE else View.GONE
    }

    private fun refresh(raw: String, allowInline: Boolean) {
        val generation = ++revision
        activeField.error = null
        if (line != null) {
            sections = emptyList()
            rows.removeAllViews()
            results.resetPosition()
            if (showWays(raw)) return
            if (privateMode) {
                engine.cancel()
                if (raw.isNotBlank() && !untouched) {
                    val title = activity.getString(R.string.line_search_web, raw)
                    val row = LineRows.row(activity, title, icon = CoreR.drawable.line_icon_search,
                        tint = LineWords.privateWords, fill = LineFill.privateRaised,
                        onTap = { activate(SuggestionAction.Search(raw)) })
                    rows.addView(row)
                }
                return
            }
        }
        val query = omniboxQuery(raw, chipScope)
        chips.forEach { (scope, button) ->
            button.isSelected = scope == query.scope
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                button.stateDescription = if (button.isSelected) activity.getString(R.string.omnibox_scope_selected) else null
            }
        }
        if (v12 && line == null) styleChips(v12Palette())
        // B18's explicit Ask controls still classify their own draft. Scoped lookups keep text in their scope.
        val askText = if (query.scope == SuggestionScope.ASK && query.scopedByPrefix) raw else query.text
        onQueryChanged(askText.takeIf { !v12 && !privateMode && query.scope in setOf(SuggestionScope.ALL, SuggestionScope.ASK) }.orEmpty())
        sections = emptyList()
        rows.removeAllViews()
        results.resetPosition()
        val lookup = if (untouched) query.copy(text = "") else query
        val policy = SuggestionPolicy(privateMode, activity.omniboxOnline(), preferences.searchSuggestionsEnabled)
        engine.query(lookup, policy, providers()) { updated ->
            if (generation != revision || !isShowing) return@query
            render(updated)
            if (line == null && allowInline && completion == null) field.post {
                if (generation == revision) maybeComplete(raw, query)
            }
        }
    }

    private fun providers(): List<SuggestionProvider> = buildList {
        add(ClipboardSuggestions(clip, activity.getString(R.string.omnibox_clipboard_link), activity.getString(R.string.omnibox_clipboard_text),
            hooks.onSearchImage?.let { activity.getString(R.string.omnibox_clipboard_image) }))
        add(TabSuggestions(tabs(), privateMode))
        if (!privateMode) {
            history?.let {
                add(RoomSuggestions(it, bookmarks = true))
                add(RoomSuggestions(it, bookmarks = false))
            }
            val selectedEngine = preferences.searchEngine
            add(SearchEngineSuggestions(selectedEngine, enabled = {
                !privateMode && preferences.searchSuggestionsEnabled && preferences.searchEngine == selectedEngine
            }))
            addAll(hostProviders)
            openAsk?.let { add(HostActionSuggestions(SuggestionScope.ASK, R.string.omnibox_ask, it)) }
            hooks.onCommand?.let { add(HostActionSuggestions(SuggestionScope.COMMANDS, R.string.omnibox_run_command, it)) }
        }
    }

    private inner class HostActionSuggestions(
        override val scope: SuggestionScope,
        private val label: Int,
        private val action: (String) -> Unit,
    ) : SuggestionProvider {
        override val id = "host-${scope.name.lowercase()}"

        override suspend fun suggest(query: String, limit: Int): List<Suggestion> {
            if (limit < 1 || query.isBlank() || (scope == SuggestionScope.COMMANDS && !query.startsWith('/'))) return emptyList()
            if (scope == SuggestionScope.ASK && addressBarInput(query) !is AddressBarInput.Ask) return emptyList()
            val suggestion = if (scope == SuggestionScope.ASK) SuggestionAction.Ask(query) else SuggestionAction.Host { action(query) }
            return listOf(Suggestion(id, activity.getString(label), suggestion, query))
        }
    }

    private fun render(updated: List<SuggestionSection>) {
        if (line != null) return renderLine(updated)
        if (v12) return renderV12(updated)
        for (section in updated.drop(sections.size)) {
            val content = verticalLayout()
            val label = text(groupLabel(section.group), 12f).apply {
                setPadding(dp(16), dp(8), dp(16), dp(4))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            }
            val children = listOf(label) + if (section.offline) {
                listOf(text(activity.getString(R.string.omnibox_offline), 15f).apply { setPadding(dp(16), dp(4), dp(16), dp(8)) })
            } else section.rows.map(::suggestionRow)
            val bottom = position == AddressBarPosition.BOTTOM
            (if (bottom) children.asReversed() else children).forEach { content.addView(it) }
            rows.addView(content, if (bottom) 0 else rows.childCount)
        }
        sections = updated
        // Ask is the final group. Publishing it early would let a later provider move an
        // already-visible button, particularly with the field at the top of the screen.
        if (!privateMode && engine.isComplete && askActions?.parent !== rows) {
            askActions?.let { rows.addView(it, if (position == AddressBarPosition.BOTTOM) 0 else rows.childCount) }
        }
    }

    /** B43 · BB83: headings 12/600 muted capitals, 48 rows with a 22 icon, hairlines between sections, read top down. */
    private fun renderV12(updated: List<SuggestionSection>) {
        val palette = v12Palette()
        val typed = typedText()
        for (section in updated.drop(sections.size)) {
            val content = verticalLayout()
            if (rows.childCount > 0 && rows.getChildAt(rows.childCount - 1) !== askActions) content.addView(v12Hairline(activity, palette))
            content.addView(v12GroupHeading(activity, palette, groupLabel(section.group)))
            if (section.offline) {
                content.addView(text(activity.getString(R.string.omnibox_offline), 15f).apply {
                    setTextColor(palette.muted)
                    setPadding(dp(16), dp(4), dp(16), dp(8))
                })
            } else section.rows.forEach { content.addView(v12SuggestionRow(it, section.group, typed, palette)) }
            rows.addView(content)
        }
        sections = updated
        // B46D: the Companion is entered from the sparkle, not the address sheet.
    }

    private fun v12SuggestionRow(row: Suggestion, group: SuggestionGroup, typed: String, palette: V12Palette): View {
        val title = SpannableString(row.title).apply {
            V12Omnibox.emphasis(group, row.title, typed)?.let { range ->
                setSpan(StyleSpan(Typeface.BOLD), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return V12Row(activity, palette, V12Omnibox.icon(group, row.action), title, row.subtitle, height = V12Omnibox.ROW).apply {
            isFocusable = true
            contentDescription = listOfNotNull(row.title, row.subtitle).joinToString("\n")
            titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            detailView?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { activate(row.action) }
            V12Omnibox.fillIn(group, row.action)?.let { value ->
                addTrailing(v12IconButton(activity, palette, V12Icon.ARROW_LEFT, activity.getString(R.string.omnibox_fill_in, row.title),
                    palette.muted) { fillIn(value) }.apply { rotation = if (position == AddressBarPosition.TOP) 45f else -45f })
            }
        }
    }

    private fun fillIn(value: String) {
        untouched = false
        completion = null
        field.requestFocus()
        setField(value, value.length)
        refresh(value, allowInline = false)
    }

    private fun suggestionRow(row: Suggestion) = object : LinearLayout(activity) {
        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    }.apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(dp(16), dp(6), dp(16), dp(6))
        val itemBackground = TypedValue()
        if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, itemBackground, true)) {
            setBackgroundResource(itemBackground.resourceId)
        }
        isFocusable = true
        contentDescription = listOfNotNull(row.title, row.subtitle).joinToString("\n")
        addView(text(row.title, 16f).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        row.subtitle?.let { addView(text(it, 13f).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) }
        setOnClickListener { activate(row.action) }
    }

    private fun groupLabel(group: SuggestionGroup): String = activity.getString(when (group) {
        SuggestionGroup.COMMANDS -> R.string.omnibox_commands
        SuggestionGroup.CLIPBOARD -> R.string.omnibox_clipboard
        SuggestionGroup.TABS -> R.string.omnibox_switch_to_tab
        SuggestionGroup.LIBRARY -> R.string.omnibox_bookmarks_and_history
        SuggestionGroup.LEMMA -> R.string.omnibox_lemma
        SuggestionGroup.MONEY -> R.string.omnibox_money
        SuggestionGroup.WEB -> R.string.omnibox_web_suggestions
        SuggestionGroup.ANSWERS -> R.string.omnibox_answers
        SuggestionGroup.ASK -> R.string.omnibox_ask
    })

    private fun enter() {
        val complete = completion?.takeIf { it.text == field.text.toString() }
        val input = complete?.text?.take(complete.suffixStart) ?: field.text.toString()
        val query = omniboxQuery(input, chipScope)
        submit(submitOmnibox(query, complete, sections, allowPrefixedAsk = !privateMode && openAsk != null))
    }

    private fun submit(submission: OmniboxSubmission) = when (submission) {
        is OmniboxSubmission.Open -> activate(submission.action)
        OmniboxSubmission.Invalid -> { activeField.error = activity.getString(R.string.invalid_address) }
        OmniboxSubmission.Ignore -> Unit
    }

    private fun activate(action: SuggestionAction) {
        when (action) {
            is SuggestionAction.Navigate -> openAddress(action.address)
            is SuggestionAction.SwitchTab -> {
                dismiss()
                selectTab(action.tabId)
            }
            is SuggestionAction.Search -> {
                if (addressBarInput(action.query) == AddressBarInput.Invalid) {
                    activeField.error = activity.getString(R.string.invalid_address)
                } else {
                    preferences.searchAddress(action.query)?.let(::openAddress)
                        ?: run { activeField.error = activity.getString(R.string.omnibox_search_engine_unavailable) }
                }
            }
            is SuggestionAction.Ask -> openAsk?.takeIf { !privateMode && addressBarInput(action.question) is AddressBarInput.Ask }
                ?.let { openHook { it(action.question) } }
            SuggestionAction.SearchImage -> hooks.onSearchImage?.let(::openHook)
            is SuggestionAction.Host -> if (!privateMode) openHook(action.open)
        }
    }

    private fun openAddress(address: String) {
        val target = webAddress(address)?.toASCIIString()
        if (target == null) activeField.error = activity.getString(R.string.invalid_address)
        else {
            dismiss()
            navigate(target)
        }
    }

    private fun openHook(action: () -> Unit) {
        dismiss()
        action()
    }

    private fun maybeComplete(raw: String, query: OmniboxQuery) {
        if (!isShowing || completion != null || suppressCompletion || field.text.toString() != raw || !field.hasFocus() ||
            field.selectionStart != raw.length || field.selectionEnd != raw.length ||
            BaseInputConnection.getComposingSpanStart(field.text) >= 0
        ) return
        val next = completeInline(raw, query, sections) ?: return
        completion = next
        setField(next.text, next.suffixStart, next.text.length)
    }

    private fun eraseCompletion(): Boolean {
        val raw = removeInlineRemainder(completion, field.text.toString(), field.selectionStart, field.selectionEnd) ?: return false
        completion = null
        suppressCompletion = true
        setField(raw, raw.length)
        return true
    }

    private fun typedText(): String = line?.editor?.text?.toString() ?: completion?.let { it.text.take(it.suffixStart) } ?: field.text.toString()

    private fun setField(value: String, start: Int, end: Int = start) {
        changingField = true
        field.setText(value)
        field.setSelection(start, end)
        changingField = false
    }

    private fun updateControls() {
        paste.visibility = if (pasteAvailable) View.VISIBLE else View.GONE
        val addressActions = if (currentAddress == null) View.GONE else View.VISIBLE
        listOf(copy, shareAction, edit).forEach { it.visibility = addressActions }
        reload.visibility = if (v12 && reloadPage != null) addressActions else View.GONE
        voice.visibility = if (hooks.onVoiceSearch == null) View.GONE else View.VISIBLE
        image.visibility = if (hooks.onSearchImage == null) View.GONE else View.VISIBLE
        val actionVisibility = if (actionButtons.any { it.visibility == View.VISIBLE }) View.VISIBLE else View.GONE
        editActions.visibility = actionVisibility
        v12EditActions.visibility = actionVisibility
        chips.forEach { (scope, button) -> button.visibility = if (scopeAvailable(scope)) View.VISIBLE else View.GONE }
    }

    private fun scopeAvailable(scope: SuggestionScope): Boolean = when (scope) {
        SuggestionScope.ALL, SuggestionScope.TABS -> true
        SuggestionScope.BOOKMARKS, SuggestionScope.HISTORY -> !privateMode
        SuggestionScope.LEMMA, SuggestionScope.MONEY -> !privateMode && hostProviders.any { it.scope == scope }
        SuggestionScope.ASK -> !privateMode && openAsk != null
        else -> false
    }

    private fun copyLink() {
        val address = currentAddress ?: return
        val payload = ClipData.newPlainText(activity.getString(R.string.omnibox_copy_link), address)
        if (privateMode) payload.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE_CLIP_EXTRA, true) }
        val manager = clipboard ?: return
        try {
            manager.setPrimaryClip(payload)
        } catch (_: SecurityException) {
            activeField.error = activity.getString(R.string.omnibox_copy_failed)
            return
        }
        pasteAvailable = true
        clip = if (privateMode) null else OmniboxClipboard.Text(address)
        updateControls()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            if (line != null) copied = true
            else Toast.makeText(activity, R.string.omnibox_link_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun scopeButton(scope: SuggestionScope, id: Int, label: Int) = button(id, label) {
        val raw = typedText()
        val query = omniboxQuery(raw, chipScope)
        chipScope = scope
        val text = if (query.scopedByPrefix) query.text.removePrefix("/") else raw
        field.requestFocus()
        completion = null
        setField(text, text.length)
        refresh(text, allowInline = false)
    }.apply {
        backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(themeColor(android.R.attr.colorAccent, 0xffa44456.toInt()), themeColor(android.R.attr.colorButtonNormal, 0xffe6e2e2.toInt())),
        )
    }

    private fun button(id: Int, label: Int, action: () -> Unit) = Button(activity).apply {
        this.id = id
        setText(label)
        isAllCaps = false
        minWidth = dp(48)
        minHeight = dp(48)
        setOnClickListener { action() }
    }

    private fun verticalLayout() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun scrollRow(id: Int, child: View) = HorizontalScrollView(activity).apply {
        this.id = id
        isHorizontalScrollBarEnabled = false
        isFocusable = false
        addView(child, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun text(value: String, size: Float) = TextView(activity).apply {
        text = value
        textSize = size
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun themeColor(attr: Int, fallback: Int): Int {
        val value = TypedValue()
        if (!activity.theme.resolveAttribute(attr, value, true)) return fallback
        return if (value.resourceId == 0) value.data else activity.getColor(value.resourceId)
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    /** The platform look of a control, kept so that turning the v12 look off restores it exactly. */
    private class PlatformStyle(view: TextView) {
        private val text = view.text
        private val background = view.background
        private val tint = view.backgroundTintList
        private val colors = view.textColors
        private val animator = view.stateListAnimator
        private val size = view.textSize
        private val typeface = view.typeface
        private val padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        private val minHeight = view.minHeight
        private val minWidth = view.minWidth
        private val minimumHeight = view.minimumHeight
        private val minimumWidth = view.minimumWidth
        private val description = view.contentDescription
        private val elevation = view.elevation
        private val gravity = view.gravity
        private val drawablePadding = view.compoundDrawablePadding

        fun restore(view: TextView) {
            view.text = text
            view.background = background
            view.backgroundTintList = tint
            view.setTextColor(colors)
            view.stateListAnimator = animator
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            view.typeface = typeface
            view.setPadding(padding[0], padding[1], padding[2], padding[3])
            view.minHeight = minHeight
            view.minWidth = minWidth
            view.minimumHeight = minimumHeight
            view.minimumWidth = minimumWidth
            view.contentDescription = description
            view.elevation = elevation
            view.gravity = gravity
            view.compoundDrawablePadding = drawablePadding
            view.setCompoundDrawablesRelative(null, null, null, null)
        }
    }

    /** A 22 icon centred in a 44 slot, with the v12 press ink: the Close control's v12 background. */
    private class V12SlotIcon(activity: Activity, palette: V12Palette, icon: V12Icon) {
        val drawable: Drawable = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            V12IconDrawable(activity, icon, palette.text, activity.v12Px(V12Sheet.ROW_ICON)),
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            },
        )
    }

    private companion object {
        val HOST_SCOPES = setOf(SuggestionScope.LEMMA, SuggestionScope.MONEY, SuggestionScope.ANSWERS)
    }
}
