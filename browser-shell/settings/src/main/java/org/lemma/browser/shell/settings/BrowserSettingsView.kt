// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.app.Activity
import android.content.Context
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.lemma.browser.shell.R

/** Native, embeddable Settings › Browser. All registered rows use the same search and Undo UI. */
class BrowserSettingsView(
    private val activity: Activity,
    private val preferences: BrowserPreferences,
    host: BrowserSettingsHost = BrowserSettingsHost(),
    private val onClose: () -> Unit,
) : LinearLayout(activity) {
    private val content = activity.settingsColumn()
    private val scroll = ScrollView(activity).apply {
        isFillViewport = true
        addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val search = EditText(activity).apply {
        setHint(R.string.b32_settings_search)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setSingleLine()
        minimumHeight = dp(48)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
    }
    private val noResults = activity.settingsText(text(R.string.b32_settings_no_results), 16f).apply {
        setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val changeMessage = activity.settingsText("", 14f).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val undo = activity.settingsButton(text(R.string.b32_settings_undo)) { undoChange() }
    private val changeBar = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(16), dp(4), dp(8), dp(4))
        addView(changeMessage, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(undo, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        visibility = GONE
    }
    private var observer: AutoCloseable? = null
    private var safeBrowsingStatus = host.safeBrowsing
    private var readSafeBrowsing: (((SafeBrowsingStatus) -> Unit) -> Unit)? = null
    private val checkSafeBrowsing = Runnable(::refreshSafeBrowsing)
    private var undoAction: (() -> Unit)? = null
    private val clearNotice = Runnable { clearChangeNotice() }
    private val editors = SettingsEditors(activity, preferences, host.siteSettings, ::showChange, ::showFailure)
    private val groups = BrowserSettingsCatalog(activity, preferences, host, editors) { safeBrowsingStatus }.groups().map { group ->
        val header = activity.settingsHeading(group.title, 16f).apply {
            setPaddingRelative(dp(16), dp(20), dp(16), dp(6))
        }
        content.addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        DisplayGroup(group.title, header, group.rows.map { row ->
            DisplayRow(activity, row) { hideKeyboard() }.also {
                content.addView(it, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        })
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(activity.settingsButton(text(R.string.b32_settings_back)) {
                hideKeyboard()
                onClose()
            }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(activity.settingsHeading(text(R.string.b32_settings_title), 24f).apply {
                setPaddingRelative(dp(8), dp(6), dp(16), dp(6))
            }, LayoutParams(0, WRAP_CONTENT, 1f))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(search, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        content.addView(noResults, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(changeBar, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                refresh()
                scroll.scrollTo(0, 0)
            }
            override fun afterTextChanged(text: Editable?) = Unit
        })
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) false else {
                hideKeyboard()
                true
            }
        }
        requestFocus()
        refresh()
    }

    /** Lets a host prefill the settings search from its own Settings screen. */
    fun searchFor(query: CharSequence) {
        search.setText(query)
        search.setSelection(search.length())
    }

    internal fun useSafeBrowsingStatus(read: ((SafeBrowsingStatus) -> Unit) -> Unit) {
        safeBrowsingStatus = SafeBrowsingStatus.Unavailable(text(R.string.b32_settings_safe_browsing_waiting))
        readSafeBrowsing = read
        if (isAttachedToWindow) post(checkSafeBrowsing)
    }

    private fun refreshSafeBrowsing() {
        readSafeBrowsing?.invoke { status ->
            if (isAttachedToWindow) {
                safeBrowsingStatus = status
                refresh()
                // The engine updates on its own schedule. Only re-read local status while Settings is visible.
                if (status is SafeBrowsingStatus.Unavailable) postDelayed(checkSafeBrowsing, 15_000)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observer = preferences.observe { activity.runOnUiThread(::refresh) }
        if (readSafeBrowsing != null) post(checkSafeBrowsing)
        refresh()
    }

    override fun onDetachedFromWindow() {
        observer?.close()
        observer = null
        removeCallbacks(checkSafeBrowsing)
        editors.close()
        clearChangeNotice()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) refresh()
    }

    private fun refresh() {
        val match = SettingsSearch(search.text)
        var anyVisible = false
        for (group in groups) {
            var groupVisible = false
            for (row in group.rows) {
                val visible = row.refresh(match, group.title)
                groupVisible = groupVisible || visible
            }
            group.header.visibility = if (groupVisible) VISIBLE else GONE
            anyVisible = anyVisible || groupVisible
        }
        noResults.visibility = if (anyVisible) GONE else VISIBLE
    }

    private fun showChange(title: String, revert: () -> Unit) {
        if (isAttachedToWindow) showNotice(text(R.string.b32_settings_updated, title), revert)
    }

    private fun showFailure(title: String) {
        if (isAttachedToWindow) showNotice(text(R.string.b32_settings_change_failed, title), null)
    }

    private fun showNotice(message: String, revert: (() -> Unit)?) {
        removeCallbacks(clearNotice)
        undoAction = revert
        changeMessage.text = message
        undo.visibility = if (revert == null) GONE else VISIBLE
        changeBar.visibility = VISIBLE
        val accessibility = activity.getSystemService(AccessibilityManager::class.java)
        val timeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && accessibility != null) {
            accessibility.getRecommendedTimeoutMillis(5_000,
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        } else 5_000
        postDelayed(clearNotice, timeout.toLong())
        refresh()
    }

    private fun clearChangeNotice() {
        removeCallbacks(clearNotice)
        undoAction = null
        changeBar.visibility = GONE
    }

    private fun undoChange() {
        val action = undoAction
        clearChangeNotice()
        action?.invoke()
        refresh()
    }

    private fun hideKeyboard() {
        val controller = activity.getSystemService(InputMethodManager::class.java)
        controller?.hideSoftInputFromWindow(windowToken, 0)
        search.clearFocus()
    }

    private fun dp(value: Int) = activity.settingsDp(value)
    private fun text(id: Int, vararg arguments: Any): String =
        if (arguments.isEmpty()) activity.getString(id) else activity.getString(id, *arguments)

    private data class DisplayGroup(val title: String, val header: View, val rows: List<DisplayRow>)
}

internal class SettingRow(
    val title: String,
    val summary: () -> String,
    val keywords: List<String> = emptyList(),
    val checked: (() -> Boolean)? = null,
    val open: (() -> Unit)? = null,
    val canOpen: () -> Boolean = { true },
)

internal data class SettingGroup(val title: String, val rows: List<SettingRow>)

private class DisplayRow(activity: Activity, private val row: SettingRow, closeKeyboard: () -> Unit) : LinearLayout(activity) {
    private val value = activity.settingsText("", 14f).apply {
        setTextColor(activity.settingsThemeColor(android.R.attr.textColorSecondary, currentTextColor))
    }
    private val toggle = row.checked?.let {
        Switch(activity).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = activity.settingsDp(48)
        setPaddingRelative(activity.settingsDp(16), activity.settingsDp(8), activity.settingsDp(16), activity.settingsDp(8))
        val labels = activity.settingsColumn().apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(activity.settingsText(row.title, 16f), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(value, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(labels, LayoutParams(0, WRAP_CONTENT, 1f))
        toggle?.let { addView(it, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = activity.settingsDp(12) }) }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        row.open?.let { open ->
            val background = TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)) {
                setBackgroundResource(background.resourceId)
            }
            setOnClickListener {
                if (row.canOpen()) {
                    closeKeyboard()
                    open()
                }
            }
        }
        accessibilityDelegate = object : AccessibilityDelegate() {
            @Suppress("DEPRECATION")
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.text = row.title
                if (isClickable) info.className = if (toggle == null) Button::class.java.name else Switch::class.java.name
                if (toggle != null) {
                    info.isCheckable = true
                    info.isChecked = toggle.isChecked
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) info.stateDescription = value.text
                else info.contentDescription = activity.getString(R.string.b32_settings_summary_accessible, row.title, value.text)
            }
        }
    }

    fun refresh(search: SettingsSearch, group: String): Boolean {
        val canOpen = row.open != null && row.canOpen()
        isClickable = canOpen
        isFocusable = canOpen
        val latest = row.summary()
        if (value.text.toString() != latest) {
            value.text = latest
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) stateDescription = latest
            else contentDescription = context.getString(R.string.b32_settings_summary_accessible, row.title, latest)
        }
        val checked = row.checked?.invoke()
        if (checked != null && toggle?.isChecked != checked) toggle?.isChecked = checked
        val matches = search.matches(row.title, group, latest, row.keywords)
        visibility = if (matches) VISIBLE else GONE
        return matches
    }
}

internal fun Context.settingsDp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()

internal fun Context.settingsColumn() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

internal fun Context.settingsText(label: String, size: Float) = TextView(this).apply {
    text = label
    textSize = size
}

internal fun Context.settingsHeading(label: String, size: Float) = settingsText(label, size).apply {
    setTypeface(typeface, android.graphics.Typeface.BOLD)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
}

internal fun Context.settingsButton(label: String, press: () -> Unit) = Button(this).apply {
    text = label
    isAllCaps = false
    minimumHeight = settingsDp(48)
    minimumWidth = settingsDp(48)
    setOnClickListener { press() }
}

private fun Context.settingsThemeColor(attribute: Int, fallback: Int): Int {
    val values = obtainStyledAttributes(intArrayOf(attribute))
    return try { values.getColor(0, fallback) } finally { values.recycle() }
}
