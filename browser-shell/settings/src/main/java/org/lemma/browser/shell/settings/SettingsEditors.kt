// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.v12RoundedButton
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.v12DialogContext
import org.lemma.browser.shell.chrome.v12GroupHeading
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.v12DialogsOn
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12Text
import android.view.Gravity
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import java.io.IOException
import org.lemma.browser.shell.siteinfo.GeckoSiteInformation
import org.lemma.browser.shell.siteinfo.showPermissionActivity
import org.lemma.browser.shell.R

internal class SettingsEditors(
    private val activity: Activity,
    private val preferences: BrowserPreferences,
    private val siteSettings: SiteSettingsBinding?,
    private val showChange: (String, () -> Unit) -> Unit,
    private val showFailure: (String) -> Unit,
) {
    private var dialog: Dialog? = null
    private val line = BrowserChromePreferences(activity).lineLook
    private val v12 get() = v12DialogsOn(activity)
    private val palette get() = V12Tokens.palette(activity)

    fun close() {
        dialog?.dismiss()
        dialog = null
    }

    fun <T : Any> save(key: BrowserPreferenceKey<T>, value: T, title: String) {
        val commit = {
            try {
                preferences.set(key, value)?.let { change ->
                    showChange(title) {
                        try {
                            if (!change.undo()) showFailure(title)
                        } catch (_: IOException) {
                            showFailure(title)
                        }
                    }
                }
            } catch (_: IOException) {
                showFailure(title)
            }
            Unit
        }
        if (key === BrowserPreferences.Autoplay && preferences[key] != value && siteSettings != null) {
            confirmAutoplayReload(commit)
        } else commit()
    }

    private fun confirmAutoplayReload(apply: () -> Unit) {
        if (v12 && !line) {
            close()
            val body = activity.settingsColumn().apply {
                val inset = activity.settingsDp(16)
                setPaddingRelative(inset, activity.settingsDp(12), inset, inset)
                addView(editorText(text(R.string.b32_autoplay_reload_message), 15f).apply {
                    v12Text(palette.muted, 15f)
                })
            }
            val sheet = v12SheetDialog(activity, palette, text(R.string.b32_autoplay_reload_title),
                text(R.string.b43_close), body, secure = false, centerWide = true, closeTarget = 48)
            body.addView(activity.settingsButton(text(R.string.b32_autoplay_apply_reload)) {
                sheet.dismiss()
                apply()
            }.apply {
                id = android.R.id.button1
                v12RoundedButton(palette, V12ButtonKind.PRIMARY)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.settingsDp(16) })
            body.addView(activity.settingsButton(text(android.R.string.cancel), sheet::dismiss).apply {
                id = android.R.id.button2
                v12RoundedButton(palette, V12ButtonKind.QUIET)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.settingsDp(4) })
            dialog = sheet
            sheet.setOnDismissListener { if (dialog === sheet) dialog = null }
            sheet.show()
            return
        }
        val body = activity.settingsColumn().apply {
            addView(editorText(text(R.string.b32_autoplay_reload_message), 16f))
        }
        show(text(R.string.b32_autoplay_reload_title), body, text(R.string.b32_autoplay_apply_reload)) {
            close()
            apply()
        }
    }

    fun <T : Any> choose(title: String, key: BrowserPreferenceKey<T>, options: List<Pair<T, String>>) {
        val chosen = preferences[key]
        choose(title, options.map { (value, label) ->
            Choice(label, chosen == value) { save(key, value, title) }
        })
    }

    fun choose(title: String, choices: List<Choice>, remove: (() -> Unit)? = null) =
        chooseEditor(title, choices, remove, page = remove == null)

    private fun chooseEditor(title: String, choices: List<Choice>, remove: (() -> Unit)?, page: Boolean) {
        val body = activity.settingsColumn()
        for (choice in choices) {
            if (line) {
                val mark = if (choice.checked) activity.lineIcon(Signs.drawable.line_icon_check, 24) else null
                body.addView(LineRows.row(activity, choice.label, end = mark, onTap = {
                    close()
                    choice.select()
                }).apply { isSelected = choice.checked })
                continue
            }
            body.addView(RadioButton(v12DialogContext(activity)).apply {
                text = choice.label
                isChecked = choice.checked
                minimumHeight = activity.settingsDp(48)
                setPaddingRelative(activity.settingsDp(8), activity.settingsDp(8), 0, activity.settingsDp(8))
                if (v12) {
                    v12Text(palette.text, 15f)
                    background = v12RowBackground(palette)
                    setPaddingRelative(activity.settingsDp(16), activity.settingsDp(8), activity.settingsDp(16), activity.settingsDp(8))
                }
                setOnClickListener {
                    close()
                    choice.select()
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (remove != null) body.addView(actionButton(text(R.string.b32_settings_remove)) {
            close()
            remove()
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        show(title, body, page = page)
    }

    fun actions(title: String, actions: List<Pair<String, () -> Unit>>) {
        val body = activity.settingsColumn()
        for ((label, action) in actions) body.addView(actionButton(label) {
            close()
            action()
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        show(title, body)
    }

    @Suppress("DEPRECATION")
    fun entry(title: String, label: Int, initial: String, error: Int, uri: Boolean = true, submit: (String) -> Boolean) {
        val body = activity.settingsColumn()
        val field = if (line) LineButtons.field(activity, text(label)) else EditText(v12DialogContext(activity))
        val entry = field.apply {
            id = View.generateViewId()
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setText(initial)
            setSelectAllOnFocus(true)
            minimumHeight = activity.settingsDp(48)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        body.addView(editorText(text(label), 16f).apply { labelFor = entry.id })
        body.addView(entry, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val invalid = editorText(text(error), 14f).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(invalid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        lateinit var window: Dialog
        val apply = {
            if (submit(entry.text.toString())) window.dismiss() else invalid.visibility = View.VISIBLE
        }
        window = if (line) show(title, body, text(R.string.b32_settings_save)) { apply() }
        else show(title, body, text(R.string.b32_settings_save)).also {
            (it as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { apply() }
        }
        entry.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) false else {
                apply()
                true
            }
        }
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        entry.requestFocus()
    }

    fun textSize(title: String) {
        val body = activity.settingsColumn()
        val value = editorText("", 16f)
        val preview = editorText(text(R.string.b32_settings_text_preview), 16f)
        val initial = preferences[BrowserPreferences.TextSizePercent]
        val slider = SeekBar(v12DialogContext(activity)).apply {
            contentDescription = title
            max = 25
            progress = (initial - 50) / 10
            minimumHeight = activity.settingsDp(48)
            isFocusable = true
        }
        fun previewSize(progress: Int) {
            val percent = 50 + progress * 10
            val valueLabel = text(R.string.b32_settings_percent, percent)
            value.text = valueLabel
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) slider.stateDescription = valueLabel
            else slider.contentDescription = text(R.string.b32_settings_summary_accessible, title, valueLabel)
            preview.textSize = 16f * percent / 100f
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = previewSize(progress)
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        previewSize(slider.progress)
        body.addView(value, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(slider, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        show(title, body, text(R.string.b32_settings_save), page = true) { window ->
            if (line) window.dismiss()
            save(BrowserPreferences.TextSizePercent, 50 + slider.progress * 10, title)
        }
    }

    fun origins(title: String, key: BrowserPreferenceKey<OriginExceptions>, httpOnly: Boolean) {
        val body = activity.settingsColumn()
        val exceptions = preferences[key].origins.sortedBy(BrowserOrigin::value)
        for (origin in exceptions) body.addView(actionButton(origin.value, text(R.string.b32_settings_remove)) {
            close()
            preferences.update(key) { it.remove(origin) }?.let { change -> showChange(title) { change.undo() } }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (exceptions.isEmpty()) emptyExceptions(body)
        body.addView(actionButton(text(R.string.b32_settings_add)) {
            entry(title, if (httpOnly) R.string.b32_settings_http_address else R.string.b32_settings_web_address,
                "", if (httpOnly) R.string.b32_settings_http_invalid else R.string.b32_settings_invalid_url) { address ->
                val origin = BrowserOrigin.fromExceptionInput(address, if (httpOnly) "http" else "https")
                if (origin == null || (httpOnly && origin.scheme != "http")) return@entry false
                preferences.update(key) { it.add(origin) }?.let { change -> showChange(title) { change.undo() } }
                true
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        show(title, body, page = true)
    }

    fun permission(
        title: String,
        permission: SitePermission,
        defaultLabel: String,
        changeDefault: () -> Unit,
        states: List<Pair<PermissionState, String>>,
    ) {
        val body = activity.settingsColumn()
        val key = BrowserPreferences.permissionExceptions(permission)
        fun populate(native: Map<BrowserOrigin, PermissionState>) {
            body.removeAllViews()
            body.addView(actionButton(text(if (line) R.string.line_site_default else R.string.b32_settings_permission_default), defaultLabel) {
                close()
                changeDefault()
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val sectionTitle = text(R.string.b32_settings_permission_exceptions, title)
            body.addView(if (line) activity.lineWords(sectionTitle, LineTypes.section)
            else if (v12) v12GroupHeading(activity, palette, sectionTitle) else activity.settingsHeading(sectionTitle, 16f).apply {
                setPaddingRelative(0, activity.settingsDp(12), 0, activity.settingsDp(4))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val exceptions = native + preferences[key].entries
            if (exceptions.isEmpty()) emptyExceptions(body)
            for ((origin, state) in exceptions.entries.sortedBy { it.key.value }) {
                val stateLabel = states.firstOrNull { it.first == state }?.second ?: permissionStateLabel(activity, state)
                body.addView(actionButton(origin.value, stateLabel) {
                    editPermissionException(title, origin, state, states) { newState ->
                        changePermissionException(title, permission, origin, native[origin], newState)
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            body.addView(actionButton(text(R.string.b32_settings_add)) {
                entry(title, R.string.b32_settings_web_address, "", R.string.b32_settings_invalid_url) { address ->
                    val origin = BrowserOrigin.fromExceptionInput(address, "https") ?: return@entry false
                    editPermissionException(title, origin, exceptions[origin], states) { state ->
                        changePermissionException(title, permission, origin, native[origin], state)
                    }
                    true
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (line) showPermissionActivity(activity, body, permission, siteSettings as? GeckoSiteInformation) { ok ->
                if (ok) close() else showFailure(title)
            }
        }
        populate(emptyMap())
        val window = show(title, body, page = true)
        siteSettings?.existingExceptions(permission) { native ->
            activity.runOnUiThread {
                if (dialog === window && window.isShowing && native.isNotEmpty()) populate(native)
            }
        }
    }

    private fun editPermissionException(
        title: String,
        origin: BrowserOrigin,
        current: PermissionState?,
        states: List<Pair<PermissionState, String>>,
        apply: (PermissionState?) -> Unit,
    ) {
        val choices = states.map { (state, label) -> Choice(label, state == current) { apply(state) } }
        val editorTitle = text(R.string.b32_settings_summary_pair, title, origin.value)
        chooseEditor(editorTitle, choices, remove = if (current == null) null else ({ apply(null) }), page = false)
    }

    private fun changePermissionException(
        title: String,
        permission: SitePermission,
        origin: BrowserOrigin,
        previousNative: PermissionState?,
        state: PermissionState?,
    ) {
        val key = BrowserPreferences.permissionExceptions(permission)
        val previous = preferences[key].entries[origin] ?: previousNative
        if (previous == state) return
        val complete: ((() -> Unit)?) -> Unit = { undoNative ->
            if (undoNative == null) {
                showFailure(title)
            } else {
                val change = preferences.update(key) {
                    if (state == null) it.remove(origin) else it.set(origin, state)
                }
                showChange(title) {
                    if (change?.undo() ?: (preferences[key].entries[origin] == state)) undoNative()
                }
            }
        }
        val commit = {
            if (siteSettings == null) complete {}
            else siteSettings.setExistingException(permission, origin, state) { undoNative ->
                activity.runOnUiThread { complete(undoNative) }
            }
        }
        if (permission == SitePermission.AUTOPLAY && siteSettings != null) confirmAutoplayReload(commit)
        else commit()
    }

    fun languages(title: String) {
        val key = BrowserPreferences.ReadingLanguages
        val body = activity.settingsColumn()
        for (tag in preferences[key].sorted()) body.addView(actionButton(languageLabel(tag), text(R.string.b32_settings_remove)) {
            close()
            preferences.update(key) { it - tag }?.let { change -> showChange(title) { change.undo() } }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(actionButton(text(R.string.b32_settings_add)) {
            entry(title, R.string.b32_settings_language_tag, "", R.string.b32_settings_language_invalid, uri = false) { value ->
                val tag = browserLanguageTag(value) ?: return@entry false
                preferences.update(key) { it + tag }?.let { change -> showChange(title) { change.undo() } }
                true
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        show(title, body, page = true)
    }

    private fun emptyExceptions(body: LinearLayout) {
        body.addView(editorText(text(R.string.b32_settings_no_exceptions), 14f).apply {
            setPaddingRelative(0, activity.settingsDp(12), 0, activity.settingsDp(12))
        })
    }

    private fun actionButton(label: String, state: String? = null, action: () -> Unit): View {
        if (line) return LineRows.row(activity, label, state, style = LineRows.Style.SETTINGS, onTap = action)
        val accessible = if (state == null) label else text(R.string.b32_settings_summary_accessible, label, state)
        if (!v12) return activity.settingsButton(accessible, action)
        return V12Row(activity, palette, null, label).apply {
            contentDescription = accessible
            titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = true
            setOnClickListener { action() }
            if (state != null) {
                addTrailing(TextView(activity).apply {
                    text = state
                    v12Text(palette.muted, 13f)
                    maxWidth = activity.settingsDp(128)
                    maxLines = 2
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                addTrailing(ImageView(activity).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setImageDrawable(V12IconDrawable(activity, V12Icon.CHEVRON_RIGHT, palette.muted, activity.settingsDp(16)))
                })
            }
        }
    }

    private fun show(
        title: String,
        body: LinearLayout,
        positive: String? = null,
        page: Boolean = false,
        commit: ((Dialog) -> Unit)? = null,
    ): Dialog {
        close()
        if (line) {
            lateinit var sheet: LineSheet
            val buttons = positive?.let {
                val ok = LineButtons.button(activity, it) { commit?.invoke(sheet) }
                val cancel = LineButtons.button(activity, text(android.R.string.cancel), LineButtons.Style.SECOND) {
                    sheet.dismiss()
                }
                LineButtons.pair(activity, ok, cancel)
            }
            sheet = LineSheet(activity, title, body, footer = buttons)
            dialog = sheet
            sheet.setOnDismissListener { if (dialog === sheet) dialog = null }
            sheet.show()
            return sheet
        }
        val fullPage = v12 && page
        val heading = if (fullPage) detailBar(title) else activity.settingsHeading(title, 20f).apply {
            if (v12) v12Text(palette.text, 18f, 600)
            val inset = activity.settingsDp(if (v12) 16 else 24)
            setPaddingRelative(inset, activity.settingsDp(18), inset, activity.settingsDp(8))
        }
        val window = V12AlertBuilder(activity).setCustomTitle(heading).setView(ScrollView(activity).apply {
            if (v12) {
                setBackgroundColor(if (fullPage) palette.page else palette.surface)
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(v12Hairline(activity, palette))
                    addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                })
                val inset = if (fullPage) 0 else activity.settingsDp(8)
                setPaddingRelative(inset, 0, inset, activity.settingsDp(8))
            } else {
                addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                setPaddingRelative(activity.settingsDp(24), 0, activity.settingsDp(24), activity.settingsDp(4))
            }
        }).setNegativeButton(android.R.string.cancel, null).apply {
            if (positive != null) setPositiveButton(positive) { owner, _ -> commit?.invoke(owner as AlertDialog) }
        }.create()
        dialog = window
        window.setOnDismissListener { if (dialog === window) dialog = null }
        window.show()
        if (fullPage) window.window?.apply {
            setBackgroundDrawable(ColorDrawable(palette.page))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
        return window
    }

    /** Keep the editor's existing actions and dismissal contract, but give list pages the Settings detail bar. */
    private fun detailBar(title: String): View = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        val wide = V12Sheet.wide(activity)
        minimumHeight = activity.settingsDp(if (wide) 64 else 56)
        setPaddingRelative(activity.settingsDp(8), 0, activity.settingsDp(16), 0)
        addView(v12IconButton(activity, palette, V12Icon.BACK, text(R.string.b32_settings_back)) {
            close()
        }, LinearLayout.LayoutParams(activity.settingsDp(48), activity.settingsDp(48)))
        addView(activity.settingsColumn().apply {
            addView(activity.settingsHeading(title, 17f).apply {
                v12Text(palette.text, 17f, 600)
                maxLines = 2
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(activity.settingsText(text(R.string.b43_browser_settings_title), 12f).apply {
                v12Text(palette.muted, 12f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun editorText(label: String, size: Float) =
        if (line) activity.lineWords(label, if (size < 16f) LineTypes.second else LineTypes.row)
        else activity.settingsText(label, size).apply {
        if (v12DialogsOn(activity)) v12Text(V12Tokens.palette(activity).text, size)
    }

    private fun text(id: Int, vararg arguments: Any): String =
        if (arguments.isEmpty()) activity.getString(id) else activity.getString(id, *arguments)

    data class Choice(val label: String, val checked: Boolean, val select: () -> Unit)
}

internal fun permissionStateLabel(activity: Activity, state: PermissionState): String = activity.getString(when (state) {
    PermissionState.ON -> R.string.b32_settings_on
    PermissionState.OFF -> R.string.b32_settings_off
    PermissionState.ASK -> R.string.b32_settings_ask
})

internal fun languageLabel(tag: String): String = java.util.Locale.forLanguageTag(tag).displayName.ifEmpty { tag }
