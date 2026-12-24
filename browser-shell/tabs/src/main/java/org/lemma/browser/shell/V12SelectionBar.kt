// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/**
 * B43: dresses [this] selection toolbar as the v12 bar and returns its grid, or null (and changes nothing) when the
 * v12 look is off. [available] is the width the page leaves; [perform] runs an action exactly as the old buttons did.
 */
internal fun HorizontalScrollView.v12SelectionBar(
    actions: List<MenuAction>,
    available: Int,
    perform: (MenuAction) -> Unit,
): View? {
    val preferences = BrowserChromePreferences(context)
    if (!preferences.v12Look) return null
    if (preferences.lineLook) return lineSelection(actions, available, perform)
    val colors = V12SelectionBar.colors(V12Sheet.night(context))
    background = GradientDrawable().apply {
        setColor(colors.fill)
        cornerRadius = context.v12Px(V12SelectionBar.RADIUS).toFloat()
    }
    elevation = context.v12Px(V12SelectionBar.ELEVATION).toFloat()
    clipToOutline = true
    val byId = actions.associateBy(MenuAction::id)
    val width = V12SelectionBar.width(available, resources.displayMetrics.density)
    val grid = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(width, WRAP_CONTENT)
    }
    V12SelectionBar.rows(actions.map(MenuAction::id)).forEachIndexed { index, row ->
        if (index > 0) grid.addView(View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(V12SelectionBar.DIVIDER)
        }, LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, context.v12Px(1))))
        val cells = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        row.mapNotNull(byId::get).forEach { action ->
            cells.addView(object : TextView(context) {
                override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
            }.apply {
                text = action.label
                val ask = action.id == MenuIds.SelectionAsk
                v12Text(if (ask) colors.ask else colors.text, V12SelectionBar.TEXT_SP, if (ask) 700 else 500)
                gravity = Gravity.CENTER
                maxLines = 2
                minHeight = context.v12Px(V12SelectionBar.CELL)
                minimumHeight = context.v12Px(V12SelectionBar.CELL)
                setPadding(context.v12Px(4), context.v12Px(8), context.v12Px(4), context.v12Px(8))
                background = RippleDrawable(ColorStateList.valueOf((colors.text and 0x00FFFFFF) or 0x1F000000), null,
                    ColorDrawable(Color.WHITE))
                isFocusable = true
                setOnClickListener { perform(action) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        // Keep the columns: an unfilled last row leaves its cells empty.
        repeat(V12SelectionBar.COLUMNS - row.size) {
            cells.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
        }
        grid.addView(cells, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    return grid
}

/**
 * B43: the inverse card of the frames' snackbars and selection bar (radius 12, elevation 6) for the page's media
 * controls and the "Bookmark saved" bar, so that no lilac Material surface shows under the v12 look.
 */
internal fun View.v12InverseCard() {
    val colors = V12SelectionBar.colors(V12Sheet.night(context))
    background = GradientDrawable().apply {
        setColor(colors.fill)
        cornerRadius = context.v12Px(V12SelectionBar.RADIUS).toFloat()
    }
    elevation = context.v12Px(V12SelectionBar.ELEVATION).toFloat()
    clipToOutline = true
}

/** B43: a text or button cell of [v12InverseCard]: 13.5 text in the card's ink, the 44 dp target, a quiet ripple. */
internal fun TextView.v12InverseCell(accent: Boolean = false) {
    val colors = V12SelectionBar.colors(V12Sheet.night(context))
    isAllCaps = false
    v12Text(if (accent) colors.ask else colors.text, V12SelectionBar.TEXT_SP, if (accent) 700 else 500)
    gravity = Gravity.CENTER
    minHeight = context.v12Px(V12SelectionBar.CELL)
    minimumHeight = context.v12Px(V12SelectionBar.CELL)
    minWidth = context.v12Px(V12SelectionBar.CELL)
    minimumWidth = context.v12Px(V12SelectionBar.CELL)
    setPadding(context.v12Px(12), context.v12Px(8), context.v12Px(12), context.v12Px(8))
    background = RippleDrawable(ColorStateList.valueOf((colors.text and 0x00FFFFFF) or 0x1F000000), null,
        ColorDrawable(Color.WHITE))
}

private fun HorizontalScrollView.lineSelection(
    actions: List<MenuAction>, available: Int, perform: (MenuAction) -> Unit,
): View {
    background = context.lineShape(LineFill.sea, 22)
    clipToOutline = true
    val row = LinearLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        gravity = Gravity.CENTER_VERTICAL
    }
    val ordered = listOf(MenuIds.SelectionExplain, MenuIds.MakeCard, MenuIds.Highlight,
        MenuIds.SelectionCopy, MenuIds.SelectionTranslate)
    val direct = ordered.mapNotNull { id -> actions.find { it.id == id } }
    val overflow = actions.filterNot { it.id in ordered }
    fun render(more: Boolean) {
        row.removeAllViews()
        val items = if (more || direct.isEmpty()) overflow else direct
        val toggle = overflow.isNotEmpty() && direct.isNotEmpty()
        val count = (items.size + if (toggle) 1 else 0).coerceAtLeast(1)
        val cell = maxOf(available / count, context.lineDp(if (context.lineLarge) 98 else 60))
        fun add(label: String, sign: Int, primary: Boolean, tap: () -> Unit) {
            val ink = if (primary) LineWords.onGold else LineWords.white
            val choice = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = cell
                minimumHeight = context.lineDp(62)
                if (primary) background = context.lineShape(LineFill.marigold, 18)
                addView(context.lineIcon(sign, if (primary) 24 else 22, ink))
                addView(context.lineWords(label, LineType(16f, 20f, 600), ink).apply { gravity = Gravity.CENTER })
                lineBox(label)
                setOnClickListener { tap() }
            }
            row.addView(choice)
        }
        if (more) add(context.getString(Signs.string.line_back), Signs.drawable.line_icon_back, false) { render(false) }
        for (action in items) {
            val (name, sign) = when (action.id) {
                MenuIds.SelectionExplain -> R.string.line_explain to Signs.drawable.line_icon_chat
                MenuIds.MakeCard -> R.string.line_card to Signs.drawable.line_icon_cards
                MenuIds.Highlight -> R.string.line_note to Signs.drawable.line_icon_pencil
                MenuIds.SelectionCopy -> R.string.line_context_copy to Signs.drawable.line_icon_copy
                MenuIds.SelectionTranslate -> R.string.line_menu_page_translate to Signs.drawable.line_icon_translate
                MenuIds.SelectionShare -> R.string.line_share to Signs.drawable.line_icon_share
                else -> 0 to Signs.drawable.line_icon_more
            }
            add(if (name == 0) action.label else context.getString(name), sign, action.id == MenuIds.SelectionExplain) {
                perform(action)
            }
        }
        if (!more && toggle) add(context.getString(R.string.line_menu_more_tools), Signs.drawable.line_icon_more, false) {
            render(true)
        }
        scrollTo(0, 0)
    }
    render(false)
    return row
}
