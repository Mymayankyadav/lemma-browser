// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.chrome.v12PopupContext
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineType
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineBox
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineLarge
import org.lemma.browser.approvals.look.lineShape
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Size
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12SlotBackground
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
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
    private val previous = icon(android.R.drawable.ic_media_previous, R.string.find_previous) { find(null, backwards = true) }
    private val next = icon(android.R.drawable.ic_media_next, R.string.find_next) { find(null) }
    private val more = icon(android.R.drawable.ic_menu_more, R.string.page_find_options, ::showOptions)
    private val closeButton = icon(android.R.drawable.ic_menu_close_clear_cancel, R.string.close_find) { onClose() }
    private val buttons = LinearLayout(activity).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }

    // B43: the v12 find row of frame native-find. The platform look keeps every view, size and colour it had.
    private val preferences = BrowserChromePreferences(activity)
    private val platformSearch = TextLook(search)
    private val platformStatus = TextLook(status)
    private val platformButton: Drawable? = previous.background
    private val platformScale: ImageView.ScaleType? = previous.scaleType
    private val searchIcon = ImageView(activity).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.CENTER
    }
    private val v12Row = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private val hairline = View(activity).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private var v12: Boolean? = null
    private var line = false
    private var lookObserver: AutoCloseable? = null
    private var shown: FindStatus = FindStatus.Clear

    init {
        orientation = VERTICAL
        search.minHeight = context.dp(48)
        applyLook(preferences.v12Look)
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lookObserver?.close()
        lookObserver = preferences.observeChromeChanges { applyLook(preferences.v12Look) }
    }

    override fun onDetachedFromWindow() {
        lookObserver?.close()
        lookObserver = null
        super.onDetachedFromWindow()
    }

    private fun find(text: String?, backwards: Boolean = false) {
        val request = ++generation
        val finder = session?.takeIf { it.isOpen }?.finder ?: run {
            show(FindStatus.Unavailable)
            return
        }
        if (search.text.isEmpty()) {
            finder.clear()
            show(FindStatus.Clear)
            return
        }
        var flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else GeckoSession.FINDER_FIND_FORWARD
        if (matchCase) flags = flags or GeckoSession.FINDER_FIND_MATCH_CASE
        if (wholeWords) flags = flags or GeckoSession.FINDER_FIND_WHOLE_WORD
        finder.setDisplayFlags(GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL)
        finder.find(text, flags).accept({ match ->
            if (request != generation) return@accept
            show(when {
                match == null -> FindStatus.Unavailable
                !match.found -> FindStatus.Empty
                match.total <= 0 -> FindStatus.Found
                else -> FindStatus.Count(match.current, match.total)
            })
        }, {
            if (request == generation) show(FindStatus.Unavailable)
        })
    }

    /** The status line: the platform look writes each message in full; v12 writes a count as "1/5". */
    private fun show(value: FindStatus) {
        shown = value
        val full = when (value) {
            FindStatus.Clear -> ""
            FindStatus.Unavailable -> resources.getString(R.string.find_unavailable)
            FindStatus.Empty -> resources.getString(R.string.find_empty)
            FindStatus.Found -> resources.getString(R.string.find_found)
            is FindStatus.Count -> resources.getString(R.string.find_count, value.current, value.total)
        }
        if (line && value is FindStatus.Count) {
            status.text = resources.getString(R.string.line_find_count, value.current, value.total)
            status.contentDescription = full
        } else if (v12 == true && value is FindStatus.Count) {
            status.text = resources.getString(R.string.b47g_find_count_short, value.current, value.total)
            // TalkBack still hears "1 of 5 matches".
            status.contentDescription = full
        } else {
            status.text = full
            status.contentDescription = null
        }
    }

    private fun showOptions(anchor: View) {
        options?.dismiss()
        val popup = PopupMenu(v12PopupContext(context), anchor)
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
        lookObserver?.close()
        lookObserver = null
        options?.dismiss()
        keyboard?.hideSoftInputFromWindow(search.windowToken, 0)
        session?.takeIf { it.isOpen }?.finder?.clear()
    }

    /**
     * B43: arranges the same field, status and buttons in the platform look (the field, then the buttons, then the
     * status) or as the v12 row of frame native-find: the accent search icon, the field without an underline, the
     * count, Previous and Next as chevrons, Find options and Close in 48 dp slots, and a hairline under the row.
     */
    private fun applyLook(on: Boolean) {
        val wasLine = line
        line = preferences.lineLook
        if (v12 == on && line == wasLine) return
        val wasV12 = v12 == true
        v12 = on
        val focused = search.hasFocus()
        listOf(search, status, previous, next, more, closeButton, searchIcon, buttons, v12Row, hairline).forEach { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        if (wasLine) {
            v12Row.background = null
            v12Row.minimumHeight = 0
            searchIcon.imageTintList = null
            searchIcon.setOnClickListener(null)
            searchIcon.isClickable = false
            searchIcon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            previous.contentDescription = resources.getString(R.string.find_previous)
            next.contentDescription = resources.getString(R.string.find_next)
            closeButton.contentDescription = resources.getString(R.string.close_find)
            for (button in listOf(previous, next, closeButton)) {
                button.setPadding(0, 0, 0, 0)
                button.imageTintList = null
            }
        }
        if (line) {
            lineRow()
        } else if (on) {
            val palette = V12Tokens.palette(context)
            setBackgroundColor(if (V12Sheet.night(context)) palette.surface else palette.page)
            searchIcon.setImageDrawable(V12IconDrawable(context, V12Icon.SEARCH, palette.accent, context.v12Px(16)))
            search.background = null
            search.v12Text(palette.text, 16f)
            search.setHintTextColor(palette.tertiary)
            search.minHeight = context.v12Px(V12Sheet.FIELD)
            search.setPaddingRelative(0, 0, context.v12Px(8), 0)
            status.v12Text(palette.muted, 12f)
            status.maxLines = 1
            status.ellipsize = TextUtils.TruncateAt.END
            status.maxWidth = context.v12Px(72)
            listOf(previous to V12Icon.CHEVRON_DOWN, next to V12Icon.CHEVRON_DOWN, more to V12Icon.MORE, closeButton to V12Icon.CLOSE)
                .forEach { (button, icon) ->
                    button.setImageDrawable(V12IconDrawable(context, icon, palette.muted, context.v12Px(V12Size.ICON)))
                    button.background = v12SlotBackground(palette)
                    button.scaleType = ImageView.ScaleType.CENTER
                    button.minimumWidth = context.v12Px(V12Sheet.ROW)
                    button.minimumHeight = context.v12Px(V12Sheet.ROW)
                }
            previous.rotation = 180f
            hairline.setBackgroundColor(palette.hairline)
            v12Row.setPaddingRelative(context.v12Px(V12Sheet.INSET), 0, context.v12Px(4), 0)
            v12Row.addView(searchIcon, LayoutParams(context.v12Px(V12Size.OMNIBOX_ICON), context.v12Px(V12Size.OMNIBOX_ICON)).apply {
                marginEnd = context.v12Px(10)
            })
            v12Row.addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            v12Row.addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.v12Px(4)
            })
            listOf(previous, next, more, closeButton).forEach { button ->
                v12Row.addView(button, LayoutParams(context.v12Px(V12Sheet.ROW), context.v12Px(V12Sheet.ROW)))
            }
            addView(v12Row, LayoutParams(LayoutParams.MATCH_PARENT, context.v12Px(V12Sheet.HEAD)))
            addView(hairline, LayoutParams(LayoutParams.MATCH_PARENT, maxOf(1, context.v12Px(1))))
        } else {
            if (wasV12) {
                background = null
                platformSearch.restore(search)
                search.minHeight = context.dp(48)
                platformStatus.restore(status)
                listOf(previous to android.R.drawable.ic_media_previous, next to android.R.drawable.ic_media_next,
                    more to android.R.drawable.ic_menu_more, closeButton to android.R.drawable.ic_menu_close_clear_cancel)
                    .forEach { (button, drawable) ->
                        button.setImageResource(drawable)
                        button.background = platformButton?.constantState?.newDrawable()?.mutate() ?: platformButton
                        platformScale?.let { button.scaleType = it }
                        button.rotation = 0f
                        button.minimumWidth = context.dp(48)
                        button.minimumHeight = context.dp(48)
                    }
            }
            addView(search, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            listOf(previous, next, more, closeButton).forEach(buttons::addView)
            addView(buttons)
            addView(status)
        }
        show(shown)
        if (focused) search.requestFocus()
    }

    private fun lineRow() {
        val ink = LineWords.barWords.of(context)
        val colour = ColorStateList.valueOf(ink)
        fun style(view: TextView, style: LineType) {
            val text = context.lineWords("", style, LineWords.barWords)
            view.typeface = text.typeface
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, text.textSize)
            view.setTextColor(ink)
            view.includeFontPadding = false
        }
        setBackgroundColor(LineFill.ground.of(context))
        v12Row.minimumHeight = context.lineDp(60)
        v12Row.background = context.lineShape(LineFill.bar, 30)
        v12Row.setPadding(context.lineDp(12), 0, context.lineDp(4), 0)
        searchIcon.setImageResource(Signs.drawable.line_icon_search)
        searchIcon.imageTintList = colour
        searchIcon.scaleType = ImageView.ScaleType.FIT_CENTER
        v12Row.addView(searchIcon, LayoutParams(context.lineDp(20), context.lineDp(20)).apply {
            marginEnd = context.lineDp(8)
        })
        search.background = null
        style(search, LineType(18f, 24f))
        search.setHintTextColor(ink)
        search.setPadding(0, 0, 0, 0)
        search.minHeight = context.lineDp(48)
        search.isSaveEnabled = false
        v12Row.addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        style(status, LineType(17f, 24f, 620))
        status.maxLines = if (context.lineLarge) 3 else 1
        status.maxWidth = context.lineDp(if (context.lineLarge) 100 else 72)
        status.ellipsize = TextUtils.TruncateAt.END
        v12Row.addView(status)
        val buttons = listOf(
            Triple(previous, Signs.drawable.line_icon_up, R.string.line_previous),
            Triple(next, Signs.drawable.line_icon_down, R.string.line_next),
            Triple(closeButton, Signs.drawable.line_icon_close, R.string.line_stop_finding),
        )
        for ((button, sign, label) in buttons) {
            button.rotation = 0f
            button.background = null
            button.imageTintList = colour
            button.setImageResource(sign)
            button.scaleType = ImageView.ScaleType.FIT_CENTER
            button.contentDescription = resources.getString(label)
            button.lineBox(button.contentDescription)
            val inset = context.lineDp(12)
            button.setPadding(inset, inset, inset, inset)
            v12Row.addView(button, LayoutParams(context.lineDp(48), context.lineDp(48)))
        }
        addView(v12Row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.lineDp(12)
            marginEnd = context.lineDp(12)
            topMargin = context.lineDp(8)
            bottomMargin = context.lineDp(20)
        })
    }

    private fun icon(drawable: Int, label: Int, action: (View) -> Unit) = ImageButton(context).apply {
        minimumWidth = context.dp(48)
        minimumHeight = context.dp(48)
        contentDescription = resources.getString(label)
        setImageResource(drawable)
        setOnClickListener(action)
    }

    /** What the platform look gave a text view, so turning v12 off puts it back as it was. */
    private class TextLook(view: TextView) {
        private val background: Drawable? = view.background
        private val size = view.textSize
        private val colors: ColorStateList? = view.textColors
        private val hints: ColorStateList? = view.hintTextColors
        private val typeface: Typeface? = view.typeface
        private val padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        private val maxLines = view.maxLines
        private val ellipsize = view.ellipsize
        private val maxWidth = view.maxWidth

        fun restore(view: TextView) {
            view.background = background?.constantState?.newDrawable()?.mutate() ?: background
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            colors?.let(view::setTextColor)
            hints?.let(view::setHintTextColor)
            view.typeface = typeface
            view.setPadding(padding[0], padding[1], padding[2], padding[3])
            view.maxLines = if (maxLines > 0) maxLines else Int.MAX_VALUE
            view.ellipsize = ellipsize
            view.maxWidth = if (maxWidth > 0) maxWidth else Int.MAX_VALUE
        }
    }
}

/** The find status: nothing, a message, or the current match of a count. */
internal sealed class FindStatus {
    object Clear : FindStatus()
    object Unavailable : FindStatus()
    object Empty : FindStatus()
    object Found : FindStatus()
    data class Count(val current: Int, val total: Int) : FindStatus()
}

/**
 * With the v12 row at the top, find sits beneath it; with the row at the bottom it sits above [before],
 * like the platform look. Moves [slot] only when it is not already in place.
 */
internal fun placeFindSlot(chrome: ViewGroup, slot: View, top: View, before: View, v12: Boolean) {
    if (slot.parent !== chrome || top.parent !== chrome || before.parent !== chrome) return
    val index = chrome.indexOfChild(slot)
    val abovePage = v12 && BrowserChromePreferences(chrome.context).addressBarPosition == AddressBarPosition.TOP
    val placed = if (abovePage) index == chrome.indexOfChild(top) + 1 else index == chrome.indexOfChild(before) - 1
    if (placed) return
    val params = slot.layoutParams
    chrome.removeView(slot)
    val target = if (abovePage) chrome.indexOfChild(top) + 1 else chrome.indexOfChild(before)
    if (params != null) chrome.addView(slot, target, params) else chrome.addView(slot, target)
}
