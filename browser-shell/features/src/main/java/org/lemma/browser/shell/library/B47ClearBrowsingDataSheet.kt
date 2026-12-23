// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.core.R as Signs
import android.app.Dialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12RoundedButton
import org.lemma.browser.shell.chrome.v12DialogsOn
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Text

/**
 * B47G: presentation of the existing clear-data operation over the current Library page.
 * The owner retains and dismisses the returned dialog with the Library lifecycle.
 * The old page is still used when v12Look is off.
 */
internal fun createB47ClearBrowsingDataSheet(
    activity: Activity,
    clear: (ClearDataRange, Set<ClearDataType>, (Result<ClearDataResult>) -> Unit) -> Unit,
    onDismiss: () -> Unit,
): Dialog? {
    if (!v12DialogsOn(activity)) return null
    val line = BrowserChromePreferences(activity).lineLook
    val palette = V12Tokens.palette(activity)
    val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        if (!line) setPaddingRelative(activity.dp(16), activity.dp(4), activity.dp(16), activity.dp(12))
    }
    val sheet = if (line) LineSheet(activity, activity.getString(R.string.line_list_clear), body)
    else v12SheetDialog(activity, palette, activity.getString(R.string.library_clear_data),
        activity.getString(R.string.b43_close), body, secure = false, centerWide = true, closeTarget = 48)
    var range = ClearDataRange.LAST_15_MINUTES
    val selected = ClearDataPolicy.defaults(range).toMutableSet()
    var waiting = false
    var child: Dialog? = null
    val rangeControl = activity.libraryButton(activity.getString(range.b47Label())) {}.apply {
        v12RoundedButton(palette, V12ButtonKind.OUTLINED, radius = 12)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        val arrow = V12IconDrawable(activity, V12Icon.CHEVRON_DOWN, palette.muted, activity.dp(16))
        arrow.setBounds(0, 0, arrow.intrinsicWidth, arrow.intrinsicHeight)
        setCompoundDrawablesRelative(null, null, arrow, null)
        setPaddingRelative(activity.dp(16), 0, activity.dp(12), 0)
    }
    val checks = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val delete = activity.libraryButton(activity.getString(R.string.library_delete_data)) {}.apply {
        if (line) libraryLook(true) else v12RoundedButton(palette, V12ButtonKind.PRIMARY)
        text = activity.getString(R.string.library_delete)
        contentDescription = activity.getString(R.string.library_delete_data)
    }
    val feedback = TextView(activity).apply {
        if (line) lineAppearance(LineTypes.second, LineWords.quiet) else v12Text(palette.muted, 13f)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
        setPaddingRelative(0, activity.dp(8), 0, activity.dp(8))
    }
    fun names(types: Set<ClearDataType>, separator: String) =
        types.joinToString(separator) { activity.getString(it.b47Label()) }

    val rangeRows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    fun render() {
        val label = activity.getString(range.b47Label())
        if (line) {
            rangeRows.removeAllViews()
            for (choice in ClearDataRange.entries) {
                val title = activity.getString(choice.b47Label())
                val check = if (choice == range) activity.lineIcon(Signs.drawable.line_icon_check, 24) else null
                val option = LineRows.row(activity, title, style = LineRows.Style.SECOND, end = check, onTap = {
                    if (!waiting && sheet.isShowing && choice != range) {
                        range = choice
                        selected.retainAll(ClearDataPolicy.allowed(range, selected))
                        render()
                    }
                }).apply { isSelected = choice == range; isEnabled = !waiting }
                rangeRows.addView(option)
            }
            delete.text = activity.getString(R.string.library_label_value,
                activity.getString(R.string.library_delete), label)
            delete.contentDescription = delete.text
        }
        rangeControl.text = label
        rangeControl.contentDescription = activity.getString(R.string.library_label_value,
            activity.getString(R.string.library_time_range), label)
        rangeControl.isEnabled = !waiting
        checks.removeAllViews()
        for (type in ClearDataType.entries) {
            val available = ClearDataPolicy.available(range, type)
            if (line) {
                val name = activity.getString(type.b47Label())
                val check = LineButtons.toggle(activity, name, available && type in selected) { checked ->
                    if (!waiting && available && sheet.isShowing) {
                        if (checked) selected.add(type) else selected.remove(type)
                        delete.isEnabled = selected.isNotEmpty()
                    }
                }.apply { isEnabled = available && !waiting }
                checks.addView(LineRows.row(activity, name,
                    if (available) null else activity.getString(R.string.library_all_time_only),
                    style = LineRows.Style.SETTINGS, end = check))
                continue
            }
            checks.addView(CheckBox(activity).apply {
                val name = activity.getString(type.b47Label())
                text = if (available) name else "$name\n${activity.getString(R.string.library_all_time_only)}"
                v12Text(palette.text, 15f)
                setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                    intArrayOf(palette.tertiary, palette.text)))
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(palette.tertiary, palette.accent, palette.muted))
                background = v12RowBackground(palette)
                minimumHeight = activity.dp(48)
                setPaddingRelative(0, activity.dp(4), 0, activity.dp(4))
                isEnabled = available && !waiting
                isChecked = available && type in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(type) else selected.remove(type)
                    delete.isEnabled = selected.isNotEmpty() && !waiting
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        delete.isEnabled = selected.isNotEmpty() && !waiting
    }

    fun showChild(dialog: Dialog) {
        if (!sheet.isShowing) return
        child?.dismiss()
        child = dialog
        dialog.setOnDismissListener { if (child === dialog) child = null }
        dialog.show()
    }

    rangeControl.setOnClickListener {
        val ranges = ClearDataRange.entries
        showChild(V12AlertBuilder(activity).setTitle(R.string.library_time_range)
            .setSingleChoiceItems(ranges.map { activity.getString(it.b47Label()) }.toTypedArray(), range.ordinal) { dialog, index ->
                dialog.dismiss()
                range = ranges[index]
                selected.retainAll(ClearDataPolicy.allowed(range, selected))
                render()
            }.setNegativeButton(android.R.string.cancel, null).create())
    }
    delete.setOnClickListener {
        val types = ClearDataPolicy.allowed(range, selected)
        if (waiting || types.isEmpty()) return@setOnClickListener
        val confirmedRange = range
        val summary = activity.getString(confirmedRange.b47Label()) + "\n\n" + names(types, "\n")
        fun beginDeletion() {
            waiting = true
            feedback.setText(R.string.library_data_deleting)
            feedback.visibility = View.VISIBLE
            render()
            clear(confirmedRange, types) { result ->
                activity.runOnUiThread {
                    if (sheet.isShowing) {
                        waiting = false
                        render()
                        feedback.text = result.fold(
                            onSuccess = { report ->
                                if (report.successful) activity.getString(R.string.library_data_deleted)
                                else {
                                    val failure = activity.getString(R.string.library_data_partial,
                                        names(report.failures.keys + report.allTimeOnly, ", "))
                                    if (report.cleared.isEmpty()) failure
                                    else activity.getString(R.string.library_data_partial_success,
                                        names(report.cleared, ", ")) + "\n" + failure
                                }
                            },
                            onFailure = { activity.getString(R.string.library_data_failed) })
                    }
                }
            }
        }
        if (line) {
            lateinit var confirmation: LineSheet
            val positive = LineButtons.button(activity, activity.getString(R.string.library_delete_data)) {
                confirmation.dismiss()
                if (!waiting && sheet.isShowing) beginDeletion()
            }
            val cancel = LineButtons.button(activity, activity.getString(android.R.string.cancel), LineButtons.Style.SECOND) {
                confirmation.dismiss()
            }
            confirmation = LineSheet(activity, activity.getString(R.string.library_confirm_clear),
                activity.lineWords(summary, LineTypes.read), footer = LineButtons.pair(activity, positive, cancel))
            showChild(confirmation)
        } else if (V12Sheet.wide(activity)) {
            val confirmationBody = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(16))
                addView(TextView(activity).apply {
                    text = summary
                    v12Text(palette.muted, 15f)
                })
            }
            val confirmation = v12SheetDialog(activity, palette, activity.getString(R.string.library_confirm_clear),
                activity.getString(R.string.b43_close), confirmationBody, secure = false, centerWide = true, closeTarget = 48)
            confirmationBody.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(activity.libraryButton(activity.getString(R.string.library_delete_data)) {
                    confirmation.dismiss()
                    beginDeletion()
                }.apply {
                    id = android.R.id.button1
                    v12RoundedButton(palette, V12ButtonKind.PRIMARY, destructive = true)
                    val trash = V12IconDrawable(activity, V12Icon.TRASH, palette.onAccent, activity.dp(18))
                    trash.setBounds(0, 0, trash.intrinsicWidth, trash.intrinsicHeight)
                    setCompoundDrawablesRelative(trash, null, null, null)
                    compoundDrawablePadding = activity.dp(8)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(activity.libraryButton(activity.getString(android.R.string.cancel), confirmation::dismiss).apply {
                    id = android.R.id.button2
                    v12RoundedButton(palette, V12ButtonKind.QUIET)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = activity.dp(8) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.dp(16) })
            showChild(confirmation)
        } else {
            showChild(V12AlertBuilder(activity).setTitle(R.string.library_confirm_clear).setMessage(summary)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.library_delete_data) { _, _ -> beginDeletion() }.create())
        }
    }
    if (line) body.addView(rangeRows, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    else body.addView(rangeControl, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    if (!line) body.addView(TextView(activity).apply {
        text = ClearDataRange.entries.joinToString(" · ") { activity.getString(it.b47Label()) }
        v12Text(palette.muted, 12f)
        setPaddingRelative(0, activity.dp(4), 0, activity.dp(8))
    })
    body.addView(checks, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    body.addView(TextView(activity).apply {
        setText(R.string.b47g_clear_all_time_note)
        if (line) lineAppearance(LineTypes.second, LineWords.quiet) else v12Text(palette.muted, 12f)
        setPaddingRelative(0, activity.dp(8), 0, activity.dp(8))
    })
    body.addView(delete, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    body.addView(feedback, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    sheet.setOnDismissListener {
        child?.dismiss()
        child = null
        onDismiss()
    }
    render()
    return sheet
}

private fun ClearDataRange.b47Label(): Int = when (this) {
    ClearDataRange.LAST_15_MINUTES -> R.string.library_last_15_minutes
    ClearDataRange.LAST_HOUR -> R.string.library_last_hour
    ClearDataRange.LAST_24_HOURS -> R.string.library_last_24_hours
    ClearDataRange.LAST_7_DAYS -> R.string.library_last_7_days
    ClearDataRange.ALL_TIME -> R.string.library_all_time
}

private fun ClearDataType.b47Label(): Int = when (this) {
    ClearDataType.HISTORY -> R.string.history_visits
    ClearDataType.COOKIES -> R.string.library_cookies_and_sites
    ClearDataType.CACHE -> R.string.library_cache
    ClearDataType.TABS -> R.string.tabs
    ClearDataType.SITE_PERMISSIONS -> R.string.library_site_permissions
    ClearDataType.DOWNLOADS -> R.string.library_downloads_list
}
