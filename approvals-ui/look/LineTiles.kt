// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.text.TextUtils
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R

object LineTiles {
    /** A short owner-driven transition. Stable keys refer only to rows in this page tray. */
    class Away(root: ViewGroup, viewport: View = root) {
        private val motion = LineAway(root, viewport)
        val running get() = motion.running
        fun begin(rows: Map<String, View>, changed: Set<String>, returning: Boolean, origin: View? = null,
                  message: View? = null) = motion.begin(rows, changed, returning, origin, message)
        fun play(rows: Map<String, View>, message: View?, done: () -> Unit = {}) = motion.play(rows, message, done)
        fun finish() = motion.finish()
    }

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
        val privateSign: Boolean = private,
        val personalSign: Boolean = false,
        val privateWindow: Boolean = false,
    )

    fun head(context: Context, name: CharSequence, group: Group, count: Int, onTap: () -> Unit) =
        head(context, name, group, count, false, onTap)

    fun head(context: Context, name: CharSequence, group: Group, count: Int, compact: Boolean, onTap: () -> Unit) =
        context.row().apply {
            lineBox(name)
            minimumHeight = context.lineDp(if (compact) 48 else 52)
            if (compact) background = context.lineShape(group.band, 16) else setBackgroundColor(group.band.of(context))
            inset(if (compact) 12 else 16, 0)
            val ink = LineWords.white.of(context)
            addView(context.lineWords(name, if (compact) LineType(18f, 24f, 660) else LineTypes.section, LineWords.white), weight())
            val loops = LineLoops.group(count)
            addView(ImageView(context).apply {
                setImageDrawable(LineLoopsDrawable(loops, resources.displayMetrics.density, ink,
                    LineWords.loopDot.of(context), ink, ink))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(context.lineDp(if (compact) 57 else 60), context.lineDp(if (compact) 32 else 36)))
            tap(LineWords.white, onTap)
        }

    /** A page in the tablet's list; the same owner supplies selection, opening and live title withdrawal. */
    fun sidePage(context: Context, title: CharSequence, selected: Boolean, private: Boolean,
                 open: () -> Unit): FrameLayout = FrameLayout(context).apply {
        val ink = if (private) LineWords.white else LineWords.words
        minimumHeight = context.lineDp(48)
        background = context.lineShape(when { private -> LineFill.violet; selected -> LineFill.ground; else -> null }, 16)
        clipToOutline = true
        isSelected = selected
        lineBox(title)
        if (selected) addView(View(context).apply { setBackgroundColor(LineEdge.goldEdge.of(context)) },
            FrameLayout.LayoutParams(context.lineDp(5), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        val row = context.row().apply {
            inset(14, 0)
            if (private) addView(context.lineIcon(R.drawable.line_icon_eyeoff, 20, ink),
                LinearLayout.LayoutParams(context.lineDp(20), context.lineDp(20)).apply { marginEnd = context.lineDp(10) })
            addView(context.lineWords(title, LineType(18f, 22f, 600, serif = !private), ink).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }, weight())
        }
        addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        tap(ink, open)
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

    /** Live titles from another window have to disappear even while a finger holds a row. */
    class Cell internal constructor(
        val view: FrameLayout, val close: View, private val name: TextView, private val ink: LineColour,
    ) {
        /** The cross stays available at its final edge while the neighbouring text area grows. */
        fun moved(previous: Rect?, returning: Boolean) {
            val old = previous ?: run {
                if (returning) LineClock(view).play("page.back", "tile.o" to { view.alpha = it })
                return
            }
            val parent = view.parent as? View ?: return
            val dy = (old.top - parent.top - view.top).toFloat()
            val dx = old.left - view.left
            if (dy == 0f && dx == 0 && old.width() == view.width) return
            val body = view.getChildAt(0)
            val clock = LineClock(view)
            clock.play(if (returning) "page.back" else "page.close", "tile.x" to { progress ->
                val remaining = 1f - progress
                view.translationY = dy * remaining
                val left = (dx * remaining).toInt().coerceIn(0, view.width)
                val right = (view.width + (old.width() + dx - view.width) * remaining).toInt()
                body.clipBounds = Rect(left, 0, right.coerceIn(left, view.width), view.height)
            }, done = {
                body.clipBounds = null
                view.translationY = 0f
            })
        }

        fun showTitle(words: CharSequence) {
            name.lineText(words, LineTypes.title, ink.of(name.context), name.context.fonts())
            name.lineBox(words)
            view.lineBox(words)
            val description = name.context.getString(R.string.line_close_title, words)
            close.contentDescription = description
            close.lineBox(description)
        }
    }

    private fun tile(context: Context, page: Page, odd: Boolean, group: Group?) =
        cell(context, page, odd, group).view

    fun cell(context: Context, page: Page, odd: Boolean, group: Group?): Cell {
        val view = FrameLayout(context)
        val ink = when {
            page.privateWindow -> LineWords.privateWords
            page.private -> LineWords.white
            else -> LineWords.words
        }
        val heading = context.lineWords(page.title, LineTypes.title, ink).apply {
            maxLines = if (context.lineLarge) 5 else if (odd) 1 else 3
            ellipsize = TextUtils.TruncateAt.END
        }
        val cross = context.lineIconButton(context.getString(R.string.line_close_title, page.title),
            R.drawable.line_icon_close, size = 20, tint = ink, onTap = page.close)
        val fill = when {
            page.privateWindow -> LineFill.privateRaised
            page.private -> LineFill.violet
            group != null -> group.tile
            else -> listOf(LineFill.tint, LineFill.lotus, LineFill.brickPale)[Math.floorMod(page.site.hashCode(), 3)]
        }
        val border = when {
            !page.selected -> null
            page.privateWindow -> LineFill.privateLight
            else -> LineEdge.goldEdge
        }
        view.minimumHeight = context.lineDp(when { context.lineLarge -> 112; odd -> 88; else -> 128 })
        view.background = context.lineShape(fill, 0, border, 5)
        view.setPadding(0, 0, 0, 0)
        view.lineBox(page.title)
        view.isSelected = page.selected
        val column = context.column().apply {
            setPaddingRelative(context.lineDp(16), context.lineDp(14), context.lineDp(48), context.lineDp(12))
            addView(heading, full().apply { weight = 1f })
            addView(context.row().apply {
                if (page.privateSign || page.personalSign) {
                    addView(context.lineIcon(if (page.privateSign) R.drawable.line_icon_eyeoff else R.drawable.line_icon_user,
                        18, ink), LinearLayout.LayoutParams(context.lineDp(18), context.lineDp(18)).apply {
                        marginEnd = context.lineDp(6)
                    })
                }
                addView(context.lineWords(page.site, LineType(16f, 20f), ink).apply {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.START
                }, weight())
            }, full())
        }
        val bodyHeight = if (context.lineLarge) FrameLayout.LayoutParams.WRAP_CONTENT else view.minimumHeight
        view.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, bodyHeight))
        val side = context.lineDp(48)
        view.addView(cross, FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.END).apply {
            marginEnd = context.lineDp(1)
            topMargin = context.lineDp(1)
        })
        view.tap(ink, page.open)
        return Cell(view, cross, heading, ink)
    }
}
