// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.v12Text
import org.mozilla.geckoview.GeckoSession

internal class MiniFindPanel(
    context: Context,
    colors: MiniColors,
    private val session: GeckoSession,
    dismiss: () -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val keyboard = context.getSystemService(InputMethodManager::class.java)
    private val query = EditText(context).apply {
        id = R.id.find_query
        setHint(R.string.find_in_page)
        setSingleLine()
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        setTextColor(colors.ink)
        setHintTextColor(colors.secondary)
        colors.palette?.let { palette ->
            background = context.miniBackground(palette.sunken, 12, palette.border)
            v12Text(palette.text, 15f)
            setPaddingRelative(context.miniPx(12), 0, context.miniPx(12), 0)
        }
        if (colors.line) {
            background = null
            lineAppearance(LineType(18f, 24f, 600))
            setHintTextColor(LineWords.quiet.of(context))
            setPaddingRelative(0, 0, 0, 0)
        }
    }
    private val result = TextView(context).apply {
        setTextColor(colors.secondary)
        setPadding(context.miniPx(12), 0, context.miniPx(12), 0)
        colors.palette?.let { v12Text(it.muted, 12f) }
        if (colors.line) {
            lineAppearance(LineType(17f, 24f))
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private var request = 0

    init {
        orientation = VERTICAL
        colors.palette?.let { setBackgroundColor(it.surface) }
        if (colors.line) setBackgroundColor(LineFill.marigoldPale.of(context))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.miniPx(if (colors.line) 56 else 48)
            addView(query, LayoutParams(0, context.miniPx(48), 1f).apply {
                marginStart = context.miniPx(if (colors.line) 18 else 8)
            })
            if (colors.line && !context.lineLarge) addView(result, LayoutParams(LayoutParams.WRAP_CONTENT, context.miniPx(48)))
            addView(miniButton(context, colors, MiniSymbol.UP, R.string.find_previous) {
                find(null, GeckoSession.FINDER_FIND_BACKWARDS)
            }, buttonSize())
            addView(miniButton(context, colors, MiniSymbol.DOWN, R.string.find_next) { find(null) }, buttonSize())
            addView(miniButton(context, colors, MiniSymbol.CLOSE, R.string.close_find, onClick = dismiss), buttonSize())
        })
        if (!colors.line || context.lineLarge) addView(result)
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = find(text.toString())
            override fun afterTextChanged(text: Editable?) = Unit
        })
        query.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            find(null)
            keyboard?.hideSoftInputFromWindow(query.windowToken, 0)
            true
        }
    }

    fun focusQuery() {
        query.requestFocus()
        query.post { if (query.hasFocus()) keyboard?.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun find(text: String?, flags: Int = GeckoSession.FINDER_FIND_FORWARD) {
        val current = ++request
        if (query.text.isEmpty()) {
            session.finder.clear()
            result.visibility = GONE
            return
        }
        session.finder.setDisplayFlags(GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL)
        session.finder.find(text, flags).accept({ match ->
            if (request != current) return@accept
            result.text = when {
                match == null -> context.getString(R.string.find_unavailable)
                !match.found -> context.getString(R.string.find_empty)
                match.total <= 0 -> context.getString(R.string.find_found)
                else -> context.getString(R.string.find_count, match.current, match.total)
            }
            result.visibility = VISIBLE
        }, {
            if (request == current) {
                result.setText(R.string.find_unavailable)
                result.visibility = VISIBLE
            }
        })
    }

    override fun close() {
        request++
        keyboard?.hideSoftInputFromWindow(query.windowToken, 0)
        if (session.isOpen) session.finder.clear()
    }

    private fun buttonSize() = LayoutParams(context.miniPx(48), context.miniPx(48))
}
