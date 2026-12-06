// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.BrowserPage

internal class FindBar(
    activity: Activity,
    private val page: BrowserPage,
    onClose: () -> Unit,
) : LinearLayout(activity), AutoCloseable {
    private val keyboard = activity.getSystemService(InputMethodManager::class.java)
    private val search = EditText(activity).apply {
        id = R.id.find_query
        setHint(R.string.find_in_page)
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setSingleLine()
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
    }
    private val status = TextView(activity).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var generation = 0

    init {
        orientation = VERTICAL
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(button(R.string.find_previous) { find(null, backwards = true) })
            addView(button(R.string.find_next) { find(null) })
            addView(button(R.string.close_find, onClose))
        })
        addView(status)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                find(text.toString())
            }
            override fun afterTextChanged(text: Editable?) = Unit
        })
        search.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            find(null)
            keyboard?.hideSoftInputFromWindow(search.windowToken, 0)
            true
        }
    }

    private fun find(text: String?, backwards: Boolean = false) {
        val request = ++generation
        if (search.text.isEmpty()) {
            page.clearFind()
            status.text = ""
            return
        }
        page.find(text, backwards) { match ->
            if (request != generation) return@find
            status.text = when {
                match == null -> resources.getString(R.string.find_unavailable)
                !match.found -> resources.getString(R.string.find_empty)
                match.total <= 0 -> resources.getString(R.string.find_found)
                else -> resources.getString(R.string.find_count, match.current, match.total)
            }
        }
    }

    fun focusQuery() {
        search.requestFocus()
        search.post { if (search.hasFocus()) keyboard?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT) }
    }

    override fun close() {
        generation++
        keyboard?.hideSoftInputFromWindow(search.windowToken, 0)
        page.clearFind()
    }

    private fun button(label: Int, action: () -> Unit) = Button(context).apply {
        setText(label)
        isAllCaps = false
        setOnClickListener { action() }
    }
}
