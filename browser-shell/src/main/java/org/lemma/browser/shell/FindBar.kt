// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.shell.pagetools.dp
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

internal class FindBar(
    activity: Activity,
    page: BrowserPage,
    onClose: () -> Unit,
) : LinearLayout(activity), AutoCloseable {
    private val session = (page.view as? GeckoView)?.session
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
    private var options: PopupMenu? = null
    private var matchCase = false
    private var wholeWords = false

    init {
        orientation = VERTICAL
        addView(search, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        search.minHeight = context.dp(48)
        addView(LinearLayout(activity).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(icon(android.R.drawable.ic_media_previous, R.string.find_previous) { find(null, backwards = true) })
            addView(icon(android.R.drawable.ic_media_next, R.string.find_next) { find(null) })
            addView(icon(android.R.drawable.ic_menu_more, R.string.page_find_options, ::showOptions))
            addView(icon(android.R.drawable.ic_menu_close_clear_cancel, R.string.close_find) { onClose() })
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
        val finder = session?.takeIf { it.isOpen }?.finder ?: run {
            status.setText(R.string.find_unavailable)
            return
        }
        if (search.text.isEmpty()) {
            finder.clear()
            status.text = ""
            return
        }
        var flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else GeckoSession.FINDER_FIND_FORWARD
        if (matchCase) flags = flags or GeckoSession.FINDER_FIND_MATCH_CASE
        if (wholeWords) flags = flags or GeckoSession.FINDER_FIND_WHOLE_WORD
        finder.setDisplayFlags(GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL)
        finder.find(text, flags).accept({ match ->
            if (request != generation) return@accept
            status.text = when {
                match == null -> resources.getString(R.string.find_unavailable)
                !match.found -> resources.getString(R.string.find_empty)
                match.total <= 0 -> resources.getString(R.string.find_found)
                else -> resources.getString(R.string.find_count, match.current, match.total)
            }
        }, {
            if (request == generation) status.setText(R.string.find_unavailable)
        })
    }

    private fun showOptions(anchor: View) {
        options?.dismiss()
        val popup = PopupMenu(context, anchor)
        options = popup
        val case = popup.menu.add(R.string.page_find_match_case).apply {
            isCheckable = true
            isChecked = matchCase
        }
        val words = popup.menu.add(R.string.page_find_whole_words).apply {
            isCheckable = true
            isChecked = wholeWords
        }
        popup.setOnMenuItemClickListener { item ->
            when (item) {
                case -> matchCase = !matchCase
                words -> wholeWords = !wholeWords
                else -> return@setOnMenuItemClickListener false
            }
            session?.takeIf { it.isOpen }?.finder?.clear()
            find(search.text.toString())
            true
        }
        popup.setOnDismissListener { if (options === popup) options = null }
        popup.show()
    }

    fun focusQuery() {
        search.requestFocus()
        search.post { if (search.hasFocus()) keyboard?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT) }
    }

    override fun close() {
        generation++
        options?.dismiss()
        keyboard?.hideSoftInputFromWindow(search.windowToken, 0)
        session?.takeIf { it.isOpen }?.finder?.clear()
    }

    private fun icon(drawable: Int, label: Int, action: (View) -> Unit) = ImageButton(context).apply {
        minimumWidth = context.dp(48)
        minimumHeight = context.dp(48)
        contentDescription = resources.getString(label)
        setImageResource(drawable)
        setOnClickListener(action)
    }
}
