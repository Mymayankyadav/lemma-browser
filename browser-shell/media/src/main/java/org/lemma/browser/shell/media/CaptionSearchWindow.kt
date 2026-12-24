// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.app.Activity
import android.app.Dialog
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.pagetools.toolScreen

/** Only visible rows hold views. Queries and caption text never leave this Personal screen. */
internal fun Activity.captionSearchWindow(
    search: CaptionSearch, seek: (Double) -> Unit,
): Dialog {
    val label = getString(R.string.line_find_moment)
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val window = toolScreen(false, root)
    root.setBackgroundColor(LineFill.ground.of(this))
    root.addView(LineRows.heading(this, label, { window.dismiss() }), MATCH_PARENT, WRAP_CONTENT)
    val field = LineButtons.field(this, label).apply {
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(500))
    }
    root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        setMargins(lineDp(20), lineDp(12), lineDp(20), lineDp(8))
    })
    val empty = lineWords(getString(R.string.find_empty), LineTypes.second, LineWords.quiet).apply {
        setPadding(lineDp(20), lineDp(12), lineDp(20), 0)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    root.addView(empty, MATCH_PARENT, WRAP_CONTENT)
    val list = ListView(this).apply {
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        emptyView = empty
    }
    root.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
        setMargins(lineDp(20), 0, lineDp(20), 0)
    })
    val choices = object : BaseAdapter() {
        var found = search.matching("")
        override fun getCount() = found.size
        override fun getItem(position: Int) = found[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cue = getItem(position)
            return LineRows.row(parent.context, cue.sentence, DateUtils.formatElapsedTime(cue.seconds.toLong()))
        }
    }
    list.adapter = choices
    list.setOnItemClickListener { _, _, index, _ ->
        if (window.isShowing && window.window?.decorView?.hasWindowFocus() == true) {
            choices.found.getOrNull(index)?.let { seek(it.seconds) }
        }
    }
    field.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            choices.found = search.matching(s?.toString().orEmpty())
            choices.notifyDataSetChanged()
            list.setSelection(0)
        }
    })
    return window
}
