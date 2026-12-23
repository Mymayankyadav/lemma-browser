// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.pagetools.v12CheckRow
import org.lemma.browser.shell.pagetools.v12ToolRow
import kotlin.math.roundToInt

internal data class LibraryAction(
    val label: CharSequence,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val run: () -> Unit,
)

internal class LibraryNavigation(
    val address: () -> Unit,
    val place: (String) -> Unit,
    val ask: () -> (() -> Unit)?,
    val choose: () -> (() -> Unit)?,
)

internal abstract class LibraryScreen(
    protected val activity: Activity,
    private val pageTitle: Int,
    private val searchHint: Int,
) {
    private val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    /** B43 VP04: the v12 detail bar, search field, rows and sheets while v12 is on (read when the screen opens). */
    protected val line = BrowserChromePreferences(activity).lineLook
    protected val v12 = BrowserChromePreferences(activity).v12Look
    protected val palette: V12Palette = V12Tokens.palette(activity)
    private val dialog = object : Dialog(activity, if (night) android.R.style.Theme_Material_NoActionBar
        else android.R.style.Theme_Material_Light_NoActionBar) {
        @Deprecated("Platform Dialog back dispatch")
        override fun onBackPressed() = back()
    }
    protected val ui: Context = dialog.context
    protected val controls = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    protected val belowSearch = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    protected val body = FrameLayout(ui)
    private val pageHeading = TextView(ui).apply {
        setText(pageTitle)
        textSize = 20f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPaddingRelative(0, ui.dp(4), 0, ui.dp(4))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        if (line) {
            text = ui.libraryTitle(pageTitle)
            lineAppearance(LineTypes.page)
        } else if (v12) {
            v12Text(palette.text, V12Library.TITLE_BAR_SP, 600)
            setPaddingRelative(0, 0, 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
    }
    /** The v12 detail bar's parent line under the title (spec section 6: 12 muted). */
    private val parentLine = TextView(ui).apply {
        setText(R.string.b43_library_parent)
        v12Text(palette.muted, V12Library.PARENT_SP)
        maxLines = 1
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val lineSearch = if (line) LineBar(ui) else null
    private val destinations = if (line) LinearLayout(ui) else null
    private val search = lineSearch?.editor ?: EditText(ui).apply {
        setHint(searchHint)
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        minimumHeight = ui.dp(48)
        visibility = if (v12 && inlineSearch) View.VISIBLE else View.GONE
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = searchChanged()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            hideKeyboard()
            true
        }
        if (v12) v12SearchField(palette, outlined = inlineSearch)
    }
    private val searchButton: android.widget.ImageView = if (line) {
        ui.lineIconButton(ui.libraryHint(searchHint), Signs.drawable.line_icon_search, onTap = ::toggleSearch)
    } else if (v12) {
        v12IconButton(ui, palette, V12Icon.SEARCH, ui.getString(searchHint)) { toggleSearch() }
    } else ui.libraryIcon(R.drawable.library_search, ui.getString(searchHint), ::toggleSearch)
    private val noticeText = ui.libraryText(14f).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (v12) v12Text(palette.text, 14f)
    }
    private val undoActions = LibraryUndo()
    private val undoButton: Button = ui.libraryButton(ui.getString(R.string.library_undo)) {
        (lineNote ?: notices).removeCallbacks(expireUndo)
        notices.visibility = View.GONE
        undoActions.restore()
    }.apply { if (v12) v12Button(palette, V12ButtonKind.QUIET) }
    private val notices: LinearLayout = LinearLayout(ui).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(ui.dp(16), ui.dp(4), ui.dp(8), ui.dp(4))
        addView(noticeText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(undoButton)
        visibility = View.GONE
        if (v12) setBackgroundColor(palette.surface)
    }
    private val lineNote = if (line) LineNote(ui) else null
    private val lineShortcuts = if (line) LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL } else null
    private val root = LinearLayout(ui).apply {
        id = R.id.library_root
        orientation = LinearLayout.VERTICAL
        isFocusableInTouchMode = true
        val bar = if (line) lineBar() else if (v12) v12Bar() else LinearLayout(ui).apply {
            id = R.id.library_bar
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(56)
            addView(ui.libraryIcon(R.drawable.library_back, ui.getString(R.string.library_back), ::back))
            addView(pageHeading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(searchButton)
            addView(ui.libraryIcon(R.drawable.library_more, ui.getString(R.string.library_more_options)) {
                showActions(topActions())
            })
        }
        if (line) setBackgroundColor(LineFill.ground.of(ui)) else if (v12) setBackgroundColor(palette.page)
        addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (!line) addView(if (v12) v12Hairline(ui, palette) else ui.libraryDivider())
        val searchParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = ui.dp(16)
            marginEnd = ui.dp(16)
            if (v12) {
                topMargin = ui.dp(12)
                bottomMargin = ui.dp(4)
            }
        }
        // The frame's History keeps the field under its "Recent visits" row, so the controls come first there.
        if (line) {
            addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(belowSearch, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        } else if (v12 && inlineSearch) {
            addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(search, searchParams)
            addView(belowSearch, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        } else {
            addView(search, searchParams)
            addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (line) {
            addView(lineNote, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            searchParams.topMargin = ui.dp(8)
            searchParams.bottomMargin = ui.dp(0)
            searchParams.marginStart = ui.dp(14)
            searchParams.marginEnd = ui.dp(14)
            addView(lineSearch, searchParams)
            addView(destinations, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        } else addView(notices, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private var starSheet: LineSheet? = null
    private var detail: View? = null
    private var detailClosed: (() -> Unit)? = null
    private var detailVisibility = emptyList<Pair<View, Int>>()
    private var child: Dialog? = null
    private val expireUndo = Runnable { clearUndo() }
    protected var active = false
        private set
    /** B46: native-history shows the search field at all times, so its bar has no Search button. */
    protected open val inlineSearch: Boolean get() = false
    protected val query: String get() = search.text.toString().trim()

    protected fun lineShortcut(label: Int, icon: Int, run: () -> Unit) {
        lineShortcuts?.addView(ui.lineIconButton(ui.getString(label), icon) {
            if (active && !detailShowing) run()
        })
    }

    private fun lineBar() = LinearLayout(ui).apply {
        id = R.id.library_bar
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(ui.dp(8), 0, ui.dp(8), 0)
        addView(ui.lineIconButton(ui.getString(R.string.library_back), Signs.drawable.line_icon_back, onTap = ::back))
        addView(pageHeading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(lineShortcuts, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        if (pageTitle != R.string.history_visits) addView(searchButton)
        addView(ui.lineIconButton(ui.getString(R.string.library_more_options), Signs.drawable.line_icon_more) {
            if (detail == null) showActions(topActions()) else closeDetail()
        })
    }

    /**
     * Spec section 6's detail bar: Back (44), the title 17/600 over the parent line "Browser" (12 muted), then
     * Search and More (44 each); 56 high on a phone and 64 wide, on the page colour over a hairline.
     */
    private fun v12Bar(): LinearLayout = LinearLayout(ui).apply {
        id = R.id.library_bar
        gravity = Gravity.CENTER_VERTICAL
        val wide = V12Sheet.wide(ui)
        minimumHeight = ui.dp(if (wide) V12Library.BAR_WIDE else V12Library.BAR_PHONE)
        setPaddingRelative(ui.dp(if (wide) 24 else 8), 0, ui.dp(if (wide) 14 else 8), 0)
        val slot = { LinearLayout.LayoutParams(ui.dp(V12Sheet.SLOT), ui.dp(V12Sheet.SLOT)) }
        addView(v12IconButton(ui, palette, V12Icon.BACK, ui.getString(R.string.library_back)) { back() }, slot())
        addView(LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(pageHeading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(parentLine, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ui.dp(4) })
        if (!inlineSearch) addView(searchButton, slot())
        addView(v12IconButton(ui, palette, V12Icon.MENU_V, ui.getString(R.string.library_more_options)) {
            showActions(if (detail == null) topActions() else listOf(action(android.R.string.cancel) { closeDetail() }))
        }, slot())
    }

    fun show() {
        if (activity.isFinishing || activity.isDestroyed) return
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.setOnDismissListener { closeChildren() }
        dialog.window?.let { window ->
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                @Suppress("DEPRECATION")
                window.setDecorFitsSystemWindows(false)
                if (!night) window.insetsController?.setSystemBarsAppearance(LIGHT_BARS, LIGHT_BARS)
                root.setOnApplyWindowInsetsListener { view, insets ->
                    val limits = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime())
                    view.setPadding(limits.left, limits.top, limits.right, limits.bottom)
                    WindowInsets.CONSUMED
                }
            }
        }
        dialog.show()
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        root.requestFocus()
        active = true
        root.viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (focused && active) resumed() }
        shown()
    }

    fun dismiss() {
        closeChildren()
        dialog.dismiss()
    }

    private fun closeChildren() {
        if (!active) return
        active = false
        clearUndo()
        child?.dismiss()
        child = null
        starSheet?.dismiss()
        closed()
    }

    protected open fun shown() {}
    protected open fun resumed() {}
    protected open fun closed() {}
    protected open fun searchChanged() {}
    protected open fun goUp(): Boolean = false
    protected abstract fun topActions(): List<LibraryAction>

    private fun back() {
        if (!active) return
        if (detail != null) {
            closeDetail()
            return
        }
        if (lineSearch?.expanded == true || (!line && search.visibility == View.VISIBLE && !(v12 && inlineSearch))) toggleSearch()
        else if (!goUp()) dismiss()
    }

    internal fun navigation(actions: LibraryNavigation?) {
        val bar = lineSearch ?: return
        val places = destinations ?: return
        fun leave(action: () -> Unit) {
            if (!active || detail != null) return
            dismiss()
            action()
        }
        val local = actions == null || pageTitle == R.string.history_visits || pageTitle == R.string.history_bookmarks
        bar.bind(LineBar.Model(
            mode = LineBar.Mode.SEARCH,
            hint = if (local) ui.libraryHint(searchHint) else null,
            editOutside = if (local || actions == null) null else ({ leave(actions.address) }),
            assistantTap = actions?.ask?.invoke()?.let { ask -> { leave(ask) } },
            assistantHold = actions?.choose?.invoke()?.let { choose -> { leave(choose) } },
            typed = { if (active) searchChanged() },
            editing = { open ->
                places.visibility = if (open) View.GONE else View.VISIBLE
                searchButton.contentDescription = ui.getString(if (open) R.string.library_close_search else searchHint)
                if (!open && active) searchChanged()
            },
            dismissOnSubmit = false,
            submit = { hideKeyboard() },
        ))
        if (actions != null) {
            val tabs = org.lemma.browser.shell.chrome.LineDestinations(ui) { route -> leave { actions.place(route) } }
            places.addView(tabs, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun toggleSearch() {
        if (lineSearch != null) {
            if (detail == null) {
                if (lineSearch.expanded) lineSearch.closeEditor() else lineSearch.openEditor()
            }
            return
        }
        if (detail != null || v12 && inlineSearch) return
        if (search.visibility == View.VISIBLE) {
            hideKeyboard()
            root.requestFocus()
            search.visibility = View.GONE
            search.text.clear()
            searchButton.contentDescription = ui.getString(searchHint)
        } else {
            search.visibility = View.VISIBLE
            searchButton.contentDescription = ui.getString(R.string.library_close_search)
            search.requestFocus()
            search.post {
                if (active && search.hasFocus()) {
                    ui.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }

    private fun hideKeyboard() {
        ui.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
    }

    protected fun setSelectedCount(count: Int?, title: CharSequence? = null) {
        pageHeading.text = if (count != null) ui.getString(R.string.library_selected, count)
        else title ?: (if (line) ui.libraryTitle(pageTitle) else ui.getString(pageTitle))
    }

    /** The count and outlined action above the persistent library search. */
    protected fun libraryHeader(count: TextView, button: Button) {
        if (!v12) return
        if (line) {
            count.lineAppearance(LineTypes.second, LineWords.quiet)
            button.libraryLook()
        } else {
            count.v12Text(palette.muted, 14f)
            button.v12Button(palette, V12ButtonKind.OUTLINED)
        }
        controls.addView(LinearLayout(ui).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(4))
            addView(count, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = ui.dp(8)
            })
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        })
    }

    /** A v12 form replaces the list under the existing detail bar, retaining its scroll and search state. */
    protected fun showDetail(title: Int, content: View, onClosed: () -> Unit) {
        check(v12 && detail == null)
        detailVisibility = (listOfNotNull(controls, lineSearch ?: search, destinations, belowSearch) +
            (0 until body.childCount).map { body.getChildAt(it) }).map { it to it.visibility }
        detailVisibility.forEach { (view, _) -> view.visibility = View.GONE }
        lineShortcuts?.visibility = View.GONE
        detail = content
        detailClosed = onClosed
        pageHeading.setText(title)
        body.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.requestFocus()
    }

    /** The folder chooser is an independent child. Closing it must preserve both edited fields. */
    protected fun showStarSheet(content: LinearLayout, onClosed: () -> Unit) {
        check(line && !detailShowing)
        val sheet = LineSheet(activity, ui.getText(R.string.line_list_star), content)
        starSheet = sheet
        sheet.setOnDismissListener {
            if (starSheet === sheet) {
                starSheet = null
                onClosed()
            }
        }
        sheet.show()
    }

    protected val detailShowing: Boolean get() = detail != null || starSheet?.acceptingInput == true

    protected fun closeDetail() {
        starSheet?.let { it.dismiss(); return }
        val view = detail ?: return
        hideKeyboard()
        root.requestFocus()
        body.removeView(view)
        lineShortcuts?.visibility = View.VISIBLE
        detail = null
        detailVisibility.forEach { (hidden, visibility) -> hidden.visibility = visibility }
        detailVisibility = emptyList()
        val closed = detailClosed
        detailClosed = null
        closed?.invoke()
    }

    protected fun savedPages(count: Int): String =
        ui.resources.getQuantityString(R.plurals.library_saved_pages, count, count)

    protected fun Button.headerGlyph(icon: V12Icon?) {
        val glyph = icon?.let {
            org.lemma.browser.shell.chrome.V12IconDrawable(ui, it, palette.text, ui.dp(18)).apply {
                setBounds(0, 0, intrinsicWidth, intrinsicHeight)
            }
        }
        setCompoundDrawablesRelative(glyph, null, null, null)
        compoundDrawablePadding = ui.dp(8)
    }

    protected fun showNotice(label: Int, undoAction: (() -> Unit)? = null) = showNotice(ui.getString(label), undoAction)

    protected fun showNotice(message: CharSequence, undoAction: (() -> Unit)? = null) {
        if (!active) return
        val preservingUndo = undoAction == null && undoActions.pending
        undoActions.add(undoAction)
        noticeText.text = if (preservingUndo) "${noticeText.text}\n$message" else message
        if (lineNote != null) {
            val label = if (undoActions.pending) ui.getString(R.string.library_undo) else null
            val undo = if (label != null) ({
                (lineNote ?: notices).removeCallbacks(expireUndo)
                if (active) undoActions.restore()
            }) else null
            val owner = activity.window.decorView.lineHost()
            if (owner != null) OverlayNotes(owner, lineNote).note(noticeText.text, label, undo)
            else lineNote.show(noticeText.text, label, undo)
        } else {
            undoButton.visibility = if (undoActions.pending) View.VISIBLE else View.GONE
            notices.visibility = View.VISIBLE
        }
        if (undoAction != null || line && preservingUndo) {
            (lineNote ?: notices).removeCallbacks(expireUndo)
            val duration = if (line) LineMotion.ms("lineLives").toInt() else UNDO_MILLIS
            val timeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ui.getSystemService(AccessibilityManager::class.java)?.getRecommendedTimeoutMillis(
                    duration, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
                ) ?: duration
            } else duration
            (lineNote ?: notices).postDelayed(expireUndo, timeout.toLong())
        }
    }

    private fun clearUndo() {
        (lineNote ?: notices).removeCallbacks(expireUndo)
        undoActions.expire()
        notices.visibility = View.GONE
    }

    protected fun failed() = showNotice(R.string.library_error)

    protected fun action(label: Int, enabled: Boolean = true, run: () -> Unit): LibraryAction =
        LibraryAction(ui.getString(label), enabled, run = run)

    protected fun showActions(actions: List<LibraryAction>, title: CharSequence? = null) =
        showSheet(title) { sheet ->
            actions.forEach { action ->
                val choose = {
                    sheet.dismiss()
                    if (active && action.enabled) action.run()
                }
                if (line) {
                    val mark = if (action.checked == true) ui.lineIcon(Signs.drawable.line_icon_check, 24) else null
                    val lineRow = LineRows.row(ui, action.label, end = mark, onTap = choose)
                    lineRow.isEnabled = action.enabled
                    lineRow.isSelected = action.checked == true
                    addView(lineRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    return@forEach
                }
                val view = if (action.checked == null) ui.libraryButton(action.label, choose) else RadioButton(ui).apply {
                    text = action.label
                    minimumHeight = ui.dp(48)
                    isChecked = action.checked
                    setOnClickListener { choose() }
                }
                if (v12) {
                    if (view is RadioButton) view.v12CheckRow(palette) else view.v12ToolRow(palette)
                    view.isAllCaps = false
                }
                view.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                view.isEnabled = action.enabled
                addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }

    protected fun showSheet(title: CharSequence? = null, content: LinearLayout.(Dialog) -> Unit) {
        if (!active) return
        child?.dismiss()
        if (line) {
            val column = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; isFocusableInTouchMode = true }
            val sheet = LineSheet(activity, title ?: ui.getString(R.string.line_list_sheet), column)
            column.content(sheet)
            sheet.setOnDismissListener { if (child === sheet) child = null }
            child = sheet
            sheet.show()
            column.requestFocus()
            return
        }
        if (v12) {
            // B43 VP04: the v12 sheet (head with Close, rows inside); the content is built once the sheet exists.
            val contentView = LinearLayout(ui).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, ui.dp(4), 0, ui.dp(8))
                isFocusableInTouchMode = true
            }
            val sheet = v12SheetDialog(activity, palette, title ?: "", ui.getString(R.string.b43_close), contentView, secure = false)
            contentView.content(sheet)
            sheet.setOnDismissListener { if (child === sheet) child = null }
            child = sheet
            sheet.show()
            contentView.requestFocus()
            return
        }
        val sheet = Dialog(activity, if (night) android.R.style.Theme_Material_Dialog_NoActionBar
            else android.R.style.Theme_Material_Light_Dialog_NoActionBar)
        val contentView = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
            isFocusableInTouchMode = true
            if (title != null) addView(ui.libraryText(18f, title).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPaddingRelative(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            })
            content(sheet)
        }
        sheet.setContentView(ScrollView(ui).apply { addView(contentView) })
        sheet.window?.apply {
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        sheet.setOnDismissListener { if (child === sheet) child = null }
        child = sheet
        sheet.show()
        sheet.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
        contentView.requestFocus()
    }

    /** B43 VP04: a sheet's button in the v12 look (the accent button or the quiet one), 16 in from the edges. */
    protected fun Button.sheetButton(primary: Boolean): Button = apply {
        if (line) {
            libraryLook(primary)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(10) }
            return@apply
        }
        if (!v12) return@apply
        v12Button(palette, if (primary) V12ButtonKind.PRIMARY else V12ButtonKind.QUIET)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = ui.dp(V12Sheet.INSET)
            marginEnd = ui.dp(V12Sheet.INSET)
            topMargin = ui.dp(8)
        }
    }

    /** B43 VP04: a sheet's text field in the v12 look (frame native-bookmark-edit: the sunken field, radius 12). */
    protected fun EditText.sheetField(): EditText = apply {
        if (line) {
            libraryInput()
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(8) }
            return@apply
        }
        if (!v12) return@apply
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(palette.sunken)
            cornerRadius = ui.dp(12).toFloat()
        }
        v12Text(palette.text, 16f)
        setHintTextColor(palette.muted)
        setPaddingRelative(ui.dp(14), 0, ui.dp(14), 0)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(V12Library.SEARCH_HEIGHT)).apply {
            marginStart = ui.dp(V12Sheet.INSET)
            marginEnd = ui.dp(V12Sheet.INSET)
            topMargin = ui.dp(8)
        }
    }

    protected fun confirm(title: Int, message: CharSequence, positive: Int, confirmed: () -> Unit) {
        if (line) return showSheet(ui.getString(title)) { sheet ->
            addView(ui.lineWords(message, LineTypes.read))
            val ok = LineButtons.button(ui, ui.getString(positive)) { sheet.dismiss(); confirmed() }
            val cancel = LineButtons.button(ui, ui.getString(android.R.string.cancel), LineButtons.Style.SECOND) { sheet.dismiss() }
            addView(LineButtons.pair(ui, ok, cancel))
        }
        if (v12) return showSheet(ui.getString(title)) { sheet ->
            addView(TextView(ui).apply {
                text = message
                v12Text(palette.muted, 15f)
                setPaddingRelative(ui.dp(V12Sheet.INSET), ui.dp(4), ui.dp(V12Sheet.INSET), ui.dp(12))
            })
            val buttons = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                marginStart = ui.dp(V12Sheet.INSET)
                marginEnd = ui.dp(V12Sheet.INSET)
                topMargin = ui.dp(8)
            }
            addView(ui.libraryButton(ui.getString(positive)) { sheet.dismiss(); confirmed() }.apply {
                v12Button(palette, V12ButtonKind.PRIMARY)
            }, buttons)
            addView(ui.libraryButton(ui.getString(android.R.string.cancel)) { sheet.dismiss() }.apply {
                v12Button(palette, V12ButtonKind.QUIET)
            }, LinearLayout.LayoutParams(buttons))
        }
        showSheet(ui.getString(title)) { sheet ->
            addView(ui.libraryText(16f, message).apply {
                setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(8))
            })
            addView(ui.libraryButton(ui.getString(positive)) { sheet.dismiss(); confirmed() })
            addView(ui.libraryButton(ui.getString(android.R.string.cancel)) { sheet.dismiss() })
        }
    }

    private companion object {
        const val UNDO_MILLIS = 5_000
        const val LIGHT_BARS = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    }
}

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.libraryButton(label: CharSequence, clicked: () -> Unit) =
    Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        isAllCaps = false
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        setOnClickListener { clicked() }
    }

internal fun Context.libraryIcon(icon: Int, label: CharSequence, clicked: () -> Unit) = ImageButton(this).apply {
    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    setImageResource(icon)
    setBackgroundResource(libraryAttribute(android.R.attr.selectableItemBackgroundBorderless).resourceId)
    contentDescription = label
    setOnClickListener { clicked() }
}

internal fun Context.libraryText(size: Float, value: CharSequence = "", secondary: Boolean = false) = TextView(this).apply {
    setTextAppearance(if (secondary) android.R.style.TextAppearance_Material_Body1
        else android.R.style.TextAppearance_Material_Body2)
    textSize = size
    text = value
    if (secondary) {
        val color = libraryAttribute(android.R.attr.textColorSecondary)
        if (color.resourceId != 0) setTextColor(getColorStateList(color.resourceId)) else setTextColor(color.data)
    } else typeface = Typeface.DEFAULT
}

internal fun Context.libraryDivider() = View(this).apply {
    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
    val color = libraryAttribute(android.R.attr.colorControlNormal)
    val rgb = if (color.resourceId == 0) color.data else getColorStateList(color.resourceId).defaultColor
    setBackgroundColor(rgb and 0x00ffffff or 0x22000000)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.libraryAttribute(attribute: Int): TypedValue = TypedValue().also {
    theme.resolveAttribute(attribute, it, true)
}
