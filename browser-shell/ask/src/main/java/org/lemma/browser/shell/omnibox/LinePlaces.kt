// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.R

/** A local path panel. No suggestion provider or browser session is consulted to rank its rows. */
internal class LinePlaces(
    private val c: Context,
    private val rows: LinearLayout,
    private val enter: (Way) -> Unit,
    private val replace: (String) -> Unit,
) {
    fun render(table: List<Way>, raw: String, found: LineWays.Found) {
        if (found.rows.isEmpty() && found.best == null && found.opens == null) {
            rows.addView(c.lineWords(c.getString(R.string.line_no_place, raw), LineType(23f, 28f, 640), balanced = true)
                .apply { setPadding(c.lineDp(20), c.lineDp(20), c.lineDp(20), c.lineDp(20)) })
            val words = raw.trimStart('/')
            if (words.isNotBlank()) addInset(LineRows.row(c, c.getString(R.string.line_search_web, words),
                icon = CoreR.drawable.line_icon_search, onTap = { replace(words) }))
            addInset(LineRows.row(c, c.getString(R.string.line_all_places), "/", CoreR.drawable.line_icon_list,
                onTap = { replace("/") }))
            return
        }
        for (way in found.rows) {
            val row = LineRows.row(c, way.name, display(way.path), sign(way.sign), end = arrow(table, way),
                onTap = { enter(way) }).lineBox("${way.name}, ${way.path}")
            addInset(row)
        }
        found.best?.let { way ->
            val best = LinearLayout(c).apply {
                lineBox("${way.name}, ${way.path}")
                minimumHeight = c.lineDp(82)
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(tone(way.tone).of(c))
                setPadding(c.lineDp(20), c.lineDp(12), c.lineDp(20), c.lineDp(12))
                val words = LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(c.lineWords(way.name, LineType(21f, 26f, 640), LineWords.white))
                    addView(c.lineWords(display(way.path), LineTypes.second, LineWords.white))
                }
                addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                arrow(table, way, LineWords.white)?.let(::addView)
                setOnClickListener { enter(way) }
            }
            rows.addView(best, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun addInset(row: View) {
        rows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = c.lineDp(20)
            marginEnd = c.lineDp(20)
        })
    }

    private fun display(path: String) = path.replace("/", "/\u200b").replace("-", "-\u200b")

    private fun arrow(table: List<Way>, way: Way, ink: LineColour = LineWords.words): View? {
        if (LineWays.inside(table, way.path).isEmpty()) return null
        val path = c.getString(R.string.line_expand_path, way.path)
        return c.lineIconButton(path, CoreR.drawable.line_icon_next, tint = ink) { replace(path) }
    }

    private fun sign(name: String) = when (name) {
        "book" -> CoreR.drawable.line_icon_book
        "moon" -> CoreR.drawable.line_icon_moon
        "cards" -> CoreR.drawable.line_icon_cards
        "chat" -> CoreR.drawable.line_icon_chat
        "redo" -> CoreR.drawable.line_icon_redo
        "home" -> CoreR.drawable.line_icon_home
        "hand" -> CoreR.drawable.line_icon_hand
        "globe" -> CoreR.drawable.line_icon_globe
        "bag" -> CoreR.drawable.line_icon_bag
        "file" -> CoreR.drawable.line_icon_file
        "bookmark" -> CoreR.drawable.line_icon_bookmark
        "star" -> CoreR.drawable.line_icon_star
        "layers" -> CoreR.drawable.line_icon_layers
        "pencil" -> CoreR.drawable.line_icon_pencil
        "clock" -> CoreR.drawable.line_icon_clock
        "tune" -> CoreR.drawable.line_icon_tune
        "sun" -> CoreR.drawable.line_icon_sun
        "bell" -> CoreR.drawable.line_icon_bell
        "check" -> CoreR.drawable.line_icon_check
        "down2" -> CoreR.drawable.line_icon_down2
        else -> CoreR.drawable.line_icon_info
    }

    private fun tone(name: String?) = when (name) {
        "brick" -> LineFill.brick
        "leaf" -> LineFill.leaf
        "plum" -> LineFill.plum
        "sea" -> LineFill.sea
        "ochre" -> LineFill.ochre
        "peacock" -> LineColour(0xff1468a3.toInt(), 0xff0d4a75.toInt())
        "slate" -> LineColour(0xff454c61.toInt(), 0xff303544.toInt())
        "moss" -> LineColour(0xff35590a.toInt(), 0xff243f06.toInt())
        else -> LineFill.neel
    }
}
