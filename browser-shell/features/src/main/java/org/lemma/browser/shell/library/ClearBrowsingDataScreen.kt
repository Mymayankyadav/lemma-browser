// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12GroupHeading
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12Text

internal class ClearBrowsingDataScreen(
    activity: Activity,
    private val clear: (ClearDataRange, Set<ClearDataType>, (Result<ClearDataResult>) -> Unit) -> Unit,
    private val backToHistory: (() -> Unit)?,
) : LibraryScreen(activity, R.string.library_clear_data, R.string.library_data_search) {
    private var range = ClearDataRange.LAST_15_MINUTES
    private val selected = ClearDataPolicy.defaults(range).toMutableSet()
    private var waiting = false
    private val rangeControl = ui.libraryButton(ui.getString(range.label()), ::pickRange)
    private val checkboxes = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    private val delete = ui.libraryButton(ui.getString(R.string.library_delete_data), ::confirmDeletion)

    override fun shown() {
        if (v12) return v12Shown()
        body.addView(ScrollView(ui).apply {
            addView(LinearLayout(ui).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
                addView(ui.libraryText(14f, ui.getString(R.string.library_time_range), secondary = true))
                addView(rangeControl)
                addView(ui.libraryDivider())
                addView(checkboxes)
                addView(delete)
            })
        })
        render()
    }

    /**
     * B43 VP04: frame v9-b12-delete-data's content in the v12 look (the kit keeps it a screen under History):
     * the time range as an outlined control under its heading, the data kinds as accent check rows, and Delete as
     * the accent button.
     */
    private fun v12Shown() {
        rangeControl.v12Button(palette, V12ButtonKind.OUTLINED)
        delete.v12Button(palette, V12ButtonKind.PRIMARY)
        val inset = ui.dp(16)
        body.addView(ScrollView(ui).apply {
            addView(LinearLayout(ui).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, ui.dp(12), 0, ui.dp(16))
                addView(v12GroupHeading(ui, palette, ui.getString(R.string.library_time_range)).apply {
                    setPaddingRelative(inset, 0, inset, ui.dp(6))
                })
                addView(rangeControl, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = inset
                    marginEnd = inset
                })
                addView(v12Hairline(ui, palette), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    maxOf(1, ui.dp(1))).apply { topMargin = ui.dp(12) })
                addView(checkboxes)
                addView(delete, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = inset
                    marginEnd = inset
                    topMargin = ui.dp(12)
                })
            })
        })
        render()
    }

    override fun searchChanged() = render()

    override fun goUp(): Boolean {
        val back = backToHistory ?: return false
        back()
        return true
    }

    override fun topActions() = listOf(action(R.string.library_reset_selection, !waiting) {
        selected.clear()
        selected.addAll(ClearDataPolicy.defaults(range))
        render()
    })

    private fun pickRange() = showActions(ClearDataRange.entries.map { option ->
        LibraryAction(ui.getString(option.label()), checked = range == option) {
            range = option
            selected.retainAll(ClearDataPolicy.allowed(range, selected))
            render()
        }
    }, ui.getString(R.string.library_time_range))

    private fun render() {
        val rangeLabel = ui.getString(range.label())
        rangeControl.text = rangeLabel
        rangeControl.contentDescription = ui.getString(R.string.library_label_value, ui.getString(R.string.library_time_range),
            rangeLabel)
        rangeControl.isEnabled = !waiting
        checkboxes.removeAllViews()
        val types = ClearDataType.entries.filter { ui.getString(it.label()).contains(query, ignoreCase = true) }
        for (type in types) {
            val available = ClearDataPolicy.available(range, type)
            checkboxes.addView(CheckBox(ui).apply {
                val label = ui.getString(type.label())
                text = if (available) label else "$label\n${ui.getString(R.string.library_all_time_only)}"
                minimumHeight = ui.dp(48)
                setPaddingRelative(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6))
                isEnabled = available && !waiting
                isChecked = available && type in selected
                if (v12) {
                    // Frame `.li` with `.cb`: the box in accent at the start, the kind 15/500, "All time only" muted.
                    v12Text(palette.text, 15f, 500)
                    setTextColor(android.content.res.ColorStateList(
                        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(palette.tertiary, palette.text)))
                    buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                    minimumHeight = ui.dp(52)
                    setPaddingRelative(ui.dp(12), ui.dp(8), ui.dp(16), ui.dp(8))
                    background = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(palette.ripple), null,
                        android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
                }
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(type) else selected.remove(type)
                    delete.isEnabled = selected.isNotEmpty() && !waiting
                }
            })
        }
        if (types.isEmpty()) checkboxes.addView(ui.libraryText(16f, ui.getString(R.string.library_no_matches), secondary = true).apply {
            if (v12) {
                v12Text(palette.muted, 15f)
                setPaddingRelative(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
            }
        })
        delete.isEnabled = selected.isNotEmpty() && !waiting
    }

    private fun confirmDeletion() {
        val types = ClearDataPolicy.allowed(range, selected)
        if (waiting || types.isEmpty()) return
        val confirmedRange = range
        val summary = ui.getString(confirmedRange.label()) + "\n\n" + names(types, "\n")
        confirm(R.string.library_confirm_clear, summary, R.string.library_delete_data) {
            waiting = true
            showNotice(R.string.library_data_deleting)
            render()
            clear(confirmedRange, types) { result ->
                if (active) {
                    waiting = false
                    render()
                    result.onSuccess { report(it) }.onFailure { showNotice(R.string.library_data_failed) }
                }
            }
        }
    }

    private fun report(result: ClearDataResult) {
        if (result.successful) {
            showNotice(R.string.library_data_deleted)
            return
        }
        val failed = result.failures.keys + result.allTimeOnly
        val failure = ui.getString(R.string.library_data_partial, names(failed, ", "))
        if (result.cleared.isEmpty()) showNotice(failure)
        else showNotice(ui.getString(R.string.library_data_partial_success, names(result.cleared, ", ")) + "\n" + failure)
    }

    private fun names(types: Set<ClearDataType>, separator: String) = types.joinToString(separator) { ui.getString(it.label()) }

    private fun ClearDataRange.label(): Int = when (this) {
        ClearDataRange.LAST_15_MINUTES -> R.string.library_last_15_minutes
        ClearDataRange.LAST_HOUR -> R.string.library_last_hour
        ClearDataRange.LAST_24_HOURS -> R.string.library_last_24_hours
        ClearDataRange.LAST_7_DAYS -> R.string.library_last_7_days
        ClearDataRange.ALL_TIME -> R.string.library_all_time
    }

    private fun ClearDataType.label(): Int = when (this) {
        ClearDataType.HISTORY -> R.string.history_visits
        ClearDataType.COOKIES -> R.string.library_cookies_and_sites
        ClearDataType.CACHE -> R.string.library_cache
        ClearDataType.TABS -> R.string.tabs
        ClearDataType.SITE_PERMISSIONS -> R.string.library_site_permissions
        ClearDataType.DOWNLOADS -> R.string.library_downloads_list
    }
}
