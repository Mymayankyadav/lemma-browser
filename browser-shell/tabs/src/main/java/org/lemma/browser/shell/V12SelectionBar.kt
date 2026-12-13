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
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/**
 * B43 · the text selection bar of frame v9-b08: an inverse card (radius 12) with the actions four to a row, 13.5 text,
 * Ask in the accent, a faint line between the rows. Every action stays one tap away: the frame's "···" overflow is not
 * used, so Define, Share and Select all (and any extension row) follow Make a card in further cells.
 */
internal object V12SelectionBar {
    const val WIDTH = 330
    const val COLUMNS = 4
    const val CELL = 44
    const val RADIUS = 12
    const val ELEVATION = 6
    const val TEXT_SP = 13.5f

    /** The frame's snackbar colours: dark by day, light at night, with the accent of each for Ask. */
    data class Colors(val fill: Int, val text: Int, val ask: Int)

    val DAY = Colors(0xFF2B2A28.toInt(), 0xFFF5F3EF.toInt(), 0xFFE993B2.toInt())
    val NIGHT = Colors(0xFFF2EFE7.toInt(), 0xFF1D1D1B.toInt(), 0xFFA8476D.toInt())

    /** rgb(128 128 128 / 30 %), the frame's line between the rows. */
    const val DIVIDER = 0x4D808080

    fun colors(night: Boolean): Colors = if (night) NIGHT else DAY

    /** The frame's order: Copy, Search, Ask, Explain, then Translate, Highlight, Make a card; the rest keep theirs. */
    private val frameOrder = listOf(
        MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain,
        MenuIds.SelectionTranslate, MenuIds.Highlight, MenuIds.MakeCard,
    )

    fun order(ids: List<String>): List<String> =
        ids.sortedBy { id -> frameOrder.indexOf(id).let { if (it < 0) frameOrder.size else it } }

    fun rows(ids: List<String>): List<List<String>> = order(ids).chunked(COLUMNS)

    /** The bar's width: the frame's 330, never wider than the page leaves. */
    fun width(available: Int, density: Float): Int {
        val frame = (WIDTH * density).toInt()
        return if (available <= 0) frame else minOf(frame, available)
    }
}

/**
 * B43: dresses [this] selection toolbar as the v12 bar and returns its grid, or null (and changes nothing) when the
 * v12 look is off. [available] is the width the page leaves; [perform] runs an action exactly as the old buttons did.
 */
internal fun HorizontalScrollView.v12SelectionBar(
    actions: List<MenuAction>,
    available: Int,
    perform: (MenuAction) -> Unit,
): View? {
    if (!BrowserChromePreferences(context).v12Look) return null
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
