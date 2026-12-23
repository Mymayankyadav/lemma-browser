// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.app.Activity
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore

internal class LineSettings(
    private val activity: Activity,
    catalog: List<SettingGroup>,
    private val close: () -> Unit,
) : LinearLayout(activity) {
    private val index = activity.lineSettingsIndex(catalog)
    private val addressLabels = setOf(words(R.string.b46_address_row), words(R.string.b32_settings_address_bar))
    private val header = activity.settingsColumn()
    private val body = activity.settingsColumn()
    private val scroll = ScrollView(activity).apply { addView(body, MATCH_PARENT, WRAP_CONTENT) }
    private val note = LineNote(activity)
    private var child: LineSheet? = null
    private var more = index.groups.none { !it.more }
    private val search = LineButtons.field(activity, words(R.string.b32_settings_search)).apply {
        setSingleLine()
        visibility = GONE
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { hideKeyboard(); true } else false
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refresh()
                scroll.scrollTo(0, 0)
            }
        })
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(LineFill.ground.of(activity))
        val x = context.lineDp(20)
        body.setPaddingRelative(x, 0, x, x)
        addView(header, MATCH_PARENT, WRAP_CONTENT)
        addView(search, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { marginStart = x; marginEnd = x })
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(note, MATCH_PARENT, WRAP_CONTENT)
        drawHeading()
        refresh()
    }

    private fun words(id: Int) = activity.getString(id)

    private fun drawHeading() {
        header.removeAllViews()
        val title = words(if (more) R.string.line_pref_more_title else R.string.line_pref_title)
        val back = { if (!handleBack()) close() }
        val row = if (more || index.groups.none { it.more }) {
            val find = activity.lineIconButton(words(R.string.b32_settings_search), Signs.drawable.line_icon_search) {
                if (search.visibility == VISIBLE) leaveSearch() else {
                    searchFor("")
                    search.requestFocus()
                    activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, 0)
                }
            }
            LineRows.heading(activity, title, back, find)
        } else LineRows.heading(activity, title, back)
        header.addView(row, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun hideKeyboard() {
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        search.clearFocus()
    }

    fun searchFor(text: CharSequence) {
        search.visibility = VISIBLE
        search.setText(text)
        search.setSelection(search.length())
    }

    private fun leaveSearch() {
        hideKeyboard()
        search.visibility = GONE
        search.text.clear()
        refresh()
    }

    private fun switch(full: Boolean) {
        more = full
        scroll.scrollTo(0, 0)
        drawHeading()
        refresh()
    }

    fun handleBack(): Boolean = when {
        search.visibility == VISIBLE -> { leaveSearch(); true }
        more && index.groups.any { !it.more } -> { switch(false); true }
        else -> false
    }

    fun notice(message: String, revert: (() -> Unit)?) {
        val label = revert?.let { words(R.string.b32_settings_undo) }
        note.show(message, label, revert?.let { undo -> { undo(); refresh() } })
        refresh()
    }

    fun refresh() {
        body.removeAllViews()
        val groups = if (search.visibility == VISIBLE) index.find(search.text)
        else index.listed(more, resources.configuration.smallestScreenWidthDp < 600, addressLabels)
        for (group in groups) {
            val heading = activity.lineWords(group.title, LineTypes.section).apply {
                setPaddingRelative(0, context.lineDp(16), 0, context.lineDp(6))
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }
            body.addView(heading, MATCH_PARENT, WRAP_CONTENT)
            for (item in group.items) {
                if (!more && search.visibility == GONE && item.title == words(R.string.line_pref_passwords) &&
                    index.groups.any { it.title == words(R.string.line_pref_sites) }) {
                    body.addView(LineRows.row(activity, words(R.string.line_site_all), style = LineRows.Style.SETTINGS,
                        onTap = { searchFor(words(R.string.line_pref_sites)) }))
                }
                body.addView(render(item), MATCH_PARENT, WRAP_CONTENT)
            }
        }
        if (search.visibility == GONE && !more && index.groups.any { it.more }) {
            body.addView(LineRows.row(activity, movesTitle(), style = LineRows.Style.SETTINGS, onTap = ::moves))
            body.addView(LineRows.row(activity, words(R.string.line_pref_more), style = LineRows.Style.SETTINGS,
                end = activity.lineIcon(Signs.drawable.line_icon_next, 24), onTap = { switch(true) }))
        } else if (groups.isEmpty()) {
            body.addView(activity.lineWords(words(R.string.b32_settings_no_results), LineTypes.row).apply {
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            })
        }
    }

    private fun owner() = activity.window.decorView.lineHost()

    private fun movesTitle() = words(if (owner()?.services?.putAside == null) R.string.line_site_moves_four
        else R.string.line_site_moves_five)

    private fun present(sheet: LineSheet) {
        child?.dismiss()
        child = sheet
        sheet.setOnDismissListener { if (child === sheet) child = null }
        sheet.show()
    }

    override fun onDetachedFromWindow() {
        child?.dismiss()
        child = null
        super.onDetachedFromWindow()
    }

    private fun moves() {
        val content = activity.settingsColumn()
        fun move(label: Int, purpose: Int) {
            content.addView(LineRows.row(activity, words(label), words(purpose), style = LineRows.Style.SETTINGS))
        }
        move(R.string.line_site_sideways, R.string.line_site_next)
        move(R.string.line_site_up, R.string.line_site_all_pages)
        if (owner()?.services?.putAside != null) move(R.string.line_site_down, R.string.line_site_waits)
        move(R.string.line_site_held, R.string.line_site_where)
        move(R.string.line_site_link, if (owner()?.assistant == null) R.string.line_site_open_local else R.string.line_site_open)
        present(LineSheet(activity, movesTitle(), content, subtitle = words(R.string.line_site_gestures_optional)))
    }

    private fun role(summary: String, launch: () -> Unit) {
        val content = activity.settingsColumn()
        val sheet = LineSheet(activity, words(R.string.line_setup_steps), content)
        val star = activity.settingsColumn()
        val instructions = activity.lineWords(words(R.string.line_setup_how), LineTypes.read)
        fun bring(detail: String?) {
            star.removeAllViews()
            star.addView(LineRows.row(activity, words(R.string.line_setup_stars), detail,
                Signs.drawable.line_icon_star, onTap = {
                    instructions.requestAccessibilityFocusForInstructions()
                }))
        }
        bring(null)
        content.addView(star)
        val held = summary == words(R.string.b32_settings_default_browser_yes)
        val unavailable = summary == words(R.string.b32_settings_default_browser_unavailable)
        val choose = {
            sheet.dismiss()
            if (isAttachedToWindow && !activity.isFinishing && !activity.isDestroyed) launch()
        }
        val button = when {
            held -> activity.lineIcon(Signs.drawable.line_icon_check, 24)
            unavailable -> null
            else -> LineButtons.button(activity, words(R.string.line_site_role_action), LineButtons.Style.SECOND, onTap = choose)
        }
        content.addView(LineRows.row(activity, words(R.string.line_site_links),
            if (held || unavailable) summary else words(R.string.line_site_settings), Signs.drawable.line_icon_link,
            end = button, onTap = if (held || unavailable) null else choose))
        content.addView(LineRows.row(activity, words(R.string.line_site_passwords),
            words(R.string.line_site_phone_passwords), Signs.drawable.line_icon_key))
        content.addView(instructions)
        content.addView(activity.lineWords(words(R.string.line_setup_back), LineTypes.second, LineWords.quiet))
        present(sheet)
        HistoryStore.personal(activity).query({ countStars() }) { result ->
            if (child === sheet && sheet.isShowing) result.getOrNull()?.let { count ->
                bring(resources.getQuantityString(R.plurals.line_setup_count, count, count))
            }
        }
    }

    private fun View.requestAccessibilityFocusForInstructions() {
        requestRectangleOnScreen(android.graphics.Rect(0, 0, width, height), false)
        performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    private fun render(item: LineSettingsIndex.Item): View {
        val row = item.row
        val isRole = row.title == words(R.string.b32_settings_default_browser)
        val enabled = row.open != null && row.canOpen()
        val open: (() -> Unit)? = if (!enabled) null else {
            {
                if (row.canOpen()) {
                    hideKeyboard()
                    row.open?.let { launch ->
                        if (isRole) role(row.summary(), launch) else launch()
                    }
                }
            }
        }
        val toggle = row.checked?.let { read ->
            LineButtons.toggle(activity, item.title, read()) {
                open?.invoke()
                // The preference owner can refuse or require confirmation.
                refresh()
            }.apply { isEnabled = enabled }
        }
        val label = if (isRole) words(R.string.line_pref_browser) else item.title
        return LineRows.row(activity, label, row.summary().takeIf(String::isNotBlank),
            style = LineRows.Style.SETTINGS, end = toggle, onTap = open)
    }
}
