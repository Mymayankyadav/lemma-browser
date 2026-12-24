// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.memory.BrowserMemoryRuntime

/** Personal Library only. A confirmation and its counts use one frozen time window. */
internal fun createLineClearDataSheet(activity: Activity, history: HistoryStore,
    data: ClearBrowsingData, dismissed: () -> Unit): Dialog {
    val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val sheet = LineSheet(activity, activity.getText(R.string.line_list_clear), body)
    val memory = BrowserMemoryRuntime.inbox(activity)
    var range = LineClearRange.FIFTEEN_MINUTES
    var window = range.window(System.currentTimeMillis())
    val selected = ClearDataPolicy.defaults(range.policy).toMutableSet()
    var notesSelected = true
    var historyCount: Int? = null
    var noteCount: Int? = null
    var busy = false
    var generation = 0
    var closed = false
    var child: Dialog? = null
    var notice: CharSequence? = null
    lateinit var render: () -> Unit

    fun counts() {
        val request = ++generation
        val countedWindow = window
        historyCount = null
        noteCount = null
        history.historyInRange(countedWindow.since, countedWindow.until) { result ->
            if (closed || request != generation) return@historyInRange
            historyCount = result.getOrNull()?.size
            if (result.isFailure) notice = activity.getText(R.string.library_data_failed)
            render()
        }
        BrowserMemoryRuntime.run({ memory.countNotes(countedWindow.since, countedWindow.until) }) { result ->
            if (closed || request != generation) return@run
            noteCount = result.getOrNull()
            if (result.isFailure) notice = activity.getText(R.string.memory_unavailable)
            render()
        }
    }

    fun confirm() {
        val confirmedRange = range
        val confirmedWindow = window
        val types = ClearDataPolicy.allowed(range.policy, selected)
        val clearNotes = notesSelected
        if (busy || (types.isEmpty() && !clearNotes)) return
        val names = types.map { activity.getString(it.lineClearTitle()) } +
            if (clearNotes) listOf(activity.getString(R.string.line_clear_notes)) else emptyList()
        lateinit var confirmation: LineSheet
        val positive = LineButtons.button(activity, activity.getText(R.string.library_delete_data), LineButtons.Style.STOP) {
            if (!busy && sheet.acceptingInput) {
                confirmation.dismiss()
                busy = true
                generation++
                notice = activity.getText(R.string.library_data_deleting)
                render()
                data.clearWindow(confirmedRange.policy, confirmedWindow, types) { result ->
                    fun finish(notes: Result<Int>) {
                        activity.runOnUiThread {
                            if (!closed) {
                                busy = false
                                notice = activity.getText(if (result.getOrNull()?.successful == true && notes.isSuccess)
                                    R.string.library_data_deleted else R.string.library_data_failed)
                                // Count the deleted interval again, not a newly sliding interval.
                                counts()
                                render()
                            }
                        }
                    }
                    if (clearNotes) BrowserMemoryRuntime.run({
                        memory.clearNotes(confirmedWindow.since, confirmedWindow.until)
                    }, ::finish) else finish(Result.success(0))
                }
            }
        }
        val cancel = LineButtons.button(activity, activity.getText(android.R.string.cancel), LineButtons.Style.SECOND) {
            confirmation.dismiss()
        }
        confirmation = LineSheet(activity, activity.getText(R.string.library_confirm_clear),
            activity.lineWords(activity.getString(confirmedRange.lineClearTitle()) + "\n\n" + names.joinToString("\n"), LineTypes.read),
            footer = LineButtons.pair(activity, positive, cancel))
        child?.dismiss()
        child = confirmation
        confirmation.show()
    }

    render = {
        body.removeAllViews()
        fun add(view: View, top: Int = 0) = body.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = activity.lineDp(top)
        })
        val ranges = LineClearChoices(activity)
        for (choice in LineClearRange.entries) {
            ranges.addView(LineButtons.button(activity, activity.getText(choice.lineClearTitle()),
                if (choice == range) LineButtons.Style.CHOSEN else LineButtons.Style.CHIP) {
                if (!busy && sheet.acceptingInput && choice != range) {
                    range = choice
                    window = range.window(System.currentTimeMillis())
                    selected.retainAll(ClearDataPolicy.allowed(range.policy, selected))
                    notice = null
                    counts()
                    render()
                }
            }.apply { isEnabled = !busy; isSelected = choice == range },
                android.view.ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        add(ranges, 8)
        for (type in listOf(ClearDataType.HISTORY, ClearDataType.COOKIES, ClearDataType.CACHE)) {
            val available = ClearDataPolicy.available(range.policy, type) && (type != ClearDataType.HISTORY || historyCount != null)
            val name = activity.getString(type.lineClearTitle())
            val count = if (type == ClearDataType.HISTORY) historyCount?.toString() else null
            val subtitle = if (!ClearDataPolicy.available(range.policy, type)) activity.getString(R.string.library_all_time_only) else count
            val toggle = LineButtons.toggle(activity, name, available && type in selected) { checked ->
                if (!busy && available && sheet.acceptingInput) {
                    if (checked) selected.add(type) else selected.remove(type)
                    render()
                }
            }.apply { isEnabled = available && !busy }
            add(LineRows.row(activity, name, subtitle, end = toggle, style = LineRows.Style.SETTINGS))
        }
        // W1-53: no form row until a host can clear forms without history or scroll state.
        val notes = activity.getText(R.string.line_clear_notes)
        add(LineRows.row(activity, notes, noteCount?.let { activity.resources.getQuantityString(R.plurals.line_note_count, it, it) },
            end = LineButtons.toggle(activity, notes, notesSelected) { checked ->
                if (!busy && noteCount != null && sheet.acceptingInput) { notesSelected = checked; render() }
            }.apply { isEnabled = !busy && noteCount != null }, style = LineRows.Style.SETTINGS))
        add(activity.lineWords(activity.getText(R.string.line_clear_stays), LineTypes.second, LineWords.quiet), 16)
        add(LineButtons.button(activity, activity.getString(R.string.line_clear_time, activity.getString(range.lineClearTitle())),
            LineButtons.Style.STOP, ::confirm).apply {
            isEnabled = !busy && historyCount != null && noteCount != null && (selected.isNotEmpty() || notesSelected)
        }, 16)
        notice?.let { add(activity.lineWords(it, LineTypes.second, LineWords.quiet).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 8) }
    }
    sheet.setOnDismissListener { closed = true; generation++; child?.dismiss(); dismissed() }
    render()
    counts()
    return sheet
}

private fun ClearDataType.lineClearTitle(): Int = when (this) {
    ClearDataType.HISTORY -> R.string.line_clear_history
    ClearDataType.COOKIES -> R.string.line_clear_cookies
    ClearDataType.CACHE -> R.string.line_clear_copies
    else -> error("Not a Line clear-data row")
}

private fun LineClearRange.lineClearTitle(): Int = when (this) {
    LineClearRange.FIFTEEN_MINUTES -> R.string.line_clear_fifteen
    LineClearRange.HOUR -> R.string.line_clear_hour
    LineClearRange.TODAY -> R.string.line_clear_today
    LineClearRange.WEEK -> R.string.line_clear_week
    LineClearRange.EVERYTHING -> R.string.line_clear_everything
}

/** Intrinsic-width chips wrap with the real window width and the owner's text size. */
private class LineClearChoices(context: android.content.Context) : android.view.ViewGroup(context) {
    private val gap = context.lineDp(8)
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val limit = MeasureSpec.getSize(widthSpec)
        var x = 0
        var y = 0
        var rowHeight = 0
        var widest = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            measureChild(child, widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + child.measuredWidth > limit) { y += rowHeight + gap; x = 0; rowHeight = 0 }
            widest = maxOf(widest, x + child.measuredWidth)
            x += child.measuredWidth + gap
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        setMeasuredDimension(resolveSize(widest, widthSpec), resolveSize(y + rowHeight, heightSpec))
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var x = 0
        var y = 0
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (x > 0 && x + child.measuredWidth > width) { y += rowHeight + gap; x = 0; rowHeight = 0 }
            val start = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) width - x - child.measuredWidth else x
            child.layout(start, y, start + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth + gap
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
    }
}
