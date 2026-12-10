// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.annotation.TargetApi
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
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
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.CompanionEntry
import org.lemma.browser.shell.ask.addressBarInput
import org.lemma.browser.shell.ask.companionEntry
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
    private val currentTabId: () -> String?,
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
    private val openAsk: ((String) -> Unit)? get() = hooks.onAsk ?: companion?.open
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
    private val fieldRow = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(closeButton)
    }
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
    private val editButtons = LinearLayout(activity).apply { listOf(paste, copy, shareAction, edit, voice, image).forEach(::addView) }
    private val editActions = scrollRow(R.id.omnibox_edit_actions, editButtons)

    private val chips = linkedMapOf(
        SuggestionScope.ALL to scopeButton(SuggestionScope.ALL, R.id.omnibox_scope_all, R.string.omnibox_all),
        SuggestionScope.TABS to scopeButton(SuggestionScope.TABS, R.id.omnibox_scope_tabs, R.string.omnibox_tabs),
        SuggestionScope.BOOKMARKS to scopeButton(SuggestionScope.BOOKMARKS, R.id.omnibox_scope_bookmarks, R.string.omnibox_bookmarks),
        SuggestionScope.HISTORY to scopeButton(SuggestionScope.HISTORY, R.id.omnibox_scope_history, R.string.omnibox_history),
        SuggestionScope.LEMMA to scopeButton(SuggestionScope.LEMMA, R.id.omnibox_scope_lemma, R.string.omnibox_lemma),
        SuggestionScope.MONEY to scopeButton(SuggestionScope.MONEY, R.id.omnibox_scope_money, R.string.omnibox_money),
        SuggestionScope.ASK to scopeButton(SuggestionScope.ASK, R.id.omnibox_scope_ask, R.string.omnibox_ask),
    )
    private val scopes = scrollRow(R.id.omnibox_scopes, LinearLayout(activity).apply { chips.values.forEach(::addView) })
    private val rows = verticalLayout().apply { id = R.id.omnibox_suggestion_rows }
    private val scrollContent = verticalLayout()
    private val results = OmniboxResults(activity).apply {
        id = R.id.omnibox_suggestions
        isFocusable = false
        addView(scrollContent, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val sheet = OmniboxSheet(activity, fieldRow, results).apply {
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
        pasteAvailable = clipboard?.hasOmniboxPasteText() == true
        clip = clipboard?.readOmniboxClipboard()
        updateControls()
        view.visibility = View.VISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) backRegistration = registerBack()
        val initial = currentAddress.orEmpty()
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
        askStatus.visibility = if (message == null || privateMode) View.GONE else View.VISIBLE
    }

    private fun placeSheet() {
        val top = position == AddressBarPosition.TOP
        scrollContent.removeAllViews()
        val controlOrder = listOf(askStatus, editActions, scopes, rows)
        (if (top) controlOrder else controlOrder.asReversed()).forEach { scrollContent.addView(it) }
        sheet.place(position)
        results.fromBottom = !top
        sheet.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (top) Gravity.TOP else Gravity.BOTTOM)
        sheet.background = GradientDrawable().apply {
            setColor(themeColor(android.R.attr.colorBackground, Color.WHITE))
            val r = dp(20).toFloat()
            cornerRadii = if (top) floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    private fun refresh(raw: String, allowInline: Boolean) {
        val generation = ++revision
        field.error = null
        val query = omniboxQuery(raw, chipScope)
        chips.forEach { (scope, button) ->
            button.isSelected = scope == query.scope
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                button.stateDescription = if (button.isSelected) activity.getString(R.string.omnibox_scope_selected) else null
            }
        }
        // B18's explicit Ask controls still classify their own draft. Scoped lookups keep text in their scope.
        val askText = if (query.scope == SuggestionScope.ASK && query.scopedByPrefix) raw else query.text
        onQueryChanged(askText.takeIf { !privateMode && query.scope in setOf(SuggestionScope.ALL, SuggestionScope.ASK) }.orEmpty())
        sections = emptyList()
        rows.removeAllViews()
        results.resetPosition()
        val lookup = if (untouched) query.copy(text = "") else query
        val policy = SuggestionPolicy(privateMode, activity.omniboxOnline(), preferences.searchSuggestionsEnabled)
        engine.query(lookup, policy, providers()) { updated ->
            render(updated)
            if (allowInline && completion == null) field.post {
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
        submit(submitOmnibox(query, complete, sections, allowPrefixedAsk = !privateMode && openAsk != null,
            currentTabId = currentTabId()))
    }

    private fun submit(submission: OmniboxSubmission) = when (submission) {
        is OmniboxSubmission.Open -> activate(submission.action)
        OmniboxSubmission.Invalid -> { field.error = activity.getString(R.string.invalid_address) }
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
                    field.error = activity.getString(R.string.invalid_address)
                } else {
                    preferences.searchAddress(action.query)?.let(::openAddress)
                        ?: run { field.error = activity.getString(R.string.omnibox_search_engine_unavailable) }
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
        if (target == null) field.error = activity.getString(R.string.invalid_address)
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
        val next = completeInline(raw, query, sections, currentTabId()) ?: return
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

    private fun typedText(): String = completion?.let { it.text.take(it.suffixStart) } ?: field.text.toString()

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
        voice.visibility = if (hooks.onVoiceSearch == null) View.GONE else View.VISIBLE
        image.visibility = if (hooks.onSearchImage == null) View.GONE else View.VISIBLE
        editActions.visibility = if ((0 until editButtons.childCount).any { editButtons.getChildAt(it).visibility == View.VISIBLE }) {
            View.VISIBLE
        } else View.GONE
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
            field.error = activity.getString(R.string.omnibox_copy_failed)
            return
        }
        pasteAvailable = true
        clip = if (privateMode) null else OmniboxClipboard.Text(address)
        updateControls()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(activity, R.string.omnibox_link_copied, Toast.LENGTH_SHORT).show()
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

    private companion object {
        val HOST_SCOPES = setOf(SuggestionScope.LEMMA, SuggestionScope.MONEY, SuggestionScope.ANSWERS)
    }
}
