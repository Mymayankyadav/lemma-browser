// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*

/** Order of use is independent of the durable order the owner chose for the main tray. */
internal fun TabSnapshot.groupsByUse() = groups.sortedByDescending { group ->
    tabs.asSequence().filter { it.groupId == group.id }.maxOfOrNull { it.lastTouchedAt } ?: group.madeAt ?: 0
}

internal class TabGroupsPage(context: Context) : LinearLayout(context) {
    init { orientation = VERTICAL }

    fun band(group: TabGroup, members: List<ManualTab>, detail: String, title: (ManualTab) -> String,
             openGroup: () -> Unit, menu: () -> Unit, open: (ManualTab) -> Unit): LinearLayout {
        val palette = LineTiles.Group.stored(group.colour.name)
        val block = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(palette.band.of(context))
            setPadding(0, 0, 0, context.lineDp(12))
        }
        val heading = LinearLayout(context).apply {
            orientation = VERTICAL
            contentDescription = context.getString(R.string.line_band_description, group.name, detail)
            minimumHeight = context.lineDp(64)
            setOnClickListener { openGroup() }
            setOnLongClickListener { menu(); true }
            addView(LineTiles.head(context, group.name, palette, members.size, openGroup).apply {
                isClickable = false
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                minimumHeight = context.lineDp(40)
            })
            addView(context.lineWords(detail, LineType(17f, 22f), LineWords.white).apply {
                setPaddingRelative(context.lineDp(16), 0, context.lineDp(16), context.lineDp(6))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        block.addView(heading, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val shown = if (members.size > 4) members.take(3) + listOf(null) else members
        for (part in shown.chunked(if (context.lineLarge) 2 else 4)) {
            val cards = LinearLayout(context).apply {
                orientation = HORIZONTAL
                isBaselineAligned = false
                setPaddingRelative(context.lineDp(12), 0, context.lineDp(12), 0)
            }
            for (page in part) {
                val label = page?.let(title) ?: context.getString(R.string.line_band_more, members.size - 3)
                cards.addView(context.lineWords(label, LineType(16f, 20f, 580)).apply {
                    minimumHeight = context.lineDp(54)
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    contentDescription = label
                    background = context.lineShape(palette.tile, 10)
                    setPadding(context.lineDp(5), context.lineDp(6), context.lineDp(5), context.lineDp(6))
                    setOnClickListener { if (page == null) openGroup() else open(page) }
                }, LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    setMargins(context.lineDp(4), context.lineDp(4), context.lineDp(4), 0)
                })
            }
            block.addView(cards, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(block, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.lineDp(8) })
        return block
    }
}
