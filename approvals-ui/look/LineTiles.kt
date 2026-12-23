// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.core.R

object LineTiles {
    enum class Group(val band: LineColour, val tile: LineColour) {
        SEA(LineFill.sea, LineFill.seaPale), BRICK(LineFill.brick, LineFill.brickPale),
        PLUM(LineFill.plum, LineFill.plumPale), BLUE(LineFill.neel, LineFill.neelPale),
        LEAF(LineFill.leaf, LineFill.mint), BRONZE(LineFill.ochre, LineFill.ochrePale);

        companion object {
            fun stored(value: String) = when (value) {
                "BLUE" -> BLUE
                "ORANGE" -> BRICK
                "GREEN" -> LEAF
                "YELLOW" -> BRONZE
                "PINK", "PURPLE" -> PLUM
                else -> SEA
            }
        }
    }

    class Page(
        val title: CharSequence,
        val site: String,
        val selected: Boolean,
        val private: Boolean,
        val open: () -> Unit,
        val close: () -> Unit,
    )

    fun head(context: Context, name: CharSequence, group: Group, count: Int, onTap: () -> Unit) =
        context.row().apply {
            lineBox(name)
            minimumHeight = context.lineDp(52)
            setBackgroundColor(group.band.of(context))
            inset(16, 0)
            val ink = LineWords.white.of(context)
            addView(context.lineWords(name, LineTypes.section, LineWords.white), weight())
            val loops = LineLoops.group(count)
            addView(ImageView(context).apply {
                setImageDrawable(LineLoopsDrawable(loops, resources.displayMetrics.density, ink,
                    LineWords.loopDot.of(context), ink, ink))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(context.lineDp(60), context.lineDp(36)))
            tap(LineWords.white, onTap)
        }

    fun grid(context: Context, pages: List<Page>, group: Group? = null) = context.column().apply {
        val columns = if (context.lineLarge) 1 else 2
        pages.chunked(columns).forEach { line ->
            addView(context.row().apply {
                isBaselineAligned = false
                line.forEach { page ->
                    addView(tile(context, page, line.size == 1, group), weight().apply {
                        height = LinearLayout.LayoutParams.MATCH_PARENT
                    })
                }
            }, full())
        }
    }

    private fun tile(context: Context, page: Page, odd: Boolean, group: Group?) = context.column().apply {
        val fill = when {
            page.private -> LineFill.privateTile
            group != null -> group.tile
            else -> listOf(LineFill.tint, LineFill.lotus, LineFill.brickPale)[Math.floorMod(page.site.hashCode(), 3)]
        }
        val border = when {
            !page.selected -> null
            page.private -> LineFill.privateLight
            else -> LineEdge.goldEdge
        }
        val ink = if (page.private) LineWords.privateWords else LineWords.words
        minimumHeight = context.lineDp(when { context.lineLarge -> 112; odd -> 88; else -> 128 })
        background = context.lineShape(fill, 0, border, 5)
        setPadding(context.lineDp(16), context.lineDp(14), context.lineDp(4), context.lineDp(4))
        lineBox(page.title)
        isSelected = page.selected
        addView(context.lineWords(page.title, LineTypes.title, ink).apply {
            maxLines = if (context.lineLarge) 5 else 3
            ellipsize = TextUtils.TruncateAt.END
        }, full().apply { weight = 1f })
        addView(context.row().apply {
            addView(context.lineWords(page.site, LineType(16f, 20f), ink).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.START
            }, weight())
            addView(context.lineIconButton(context.getString(R.string.line_close_title, page.title),
                R.drawable.line_icon_close, tint = ink, onTap = page.close))
        }, full())
        tap(ink, page.open)
    }
}
