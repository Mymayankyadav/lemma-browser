// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.R

internal class LineGroupBar(context: Context) : HorizontalScrollView(context) {
    data class Entry(val id: String, val label: String)
    data class Group(
        val title: String, val colour: LineTiles.Group, val pages: List<Entry>, val active: String,
        val select: (String) -> Unit, val open: () -> Unit, val add: (() -> Unit)?,
    )

    init {
        visibility = GONE
        isHorizontalScrollBarEnabled = false
    }

    fun show(group: Group?) {
        removeAllViews()
        visibility = if (group == null) GONE else VISIBLE
        if (group == null) return
        setBackgroundColor(group.colour.band.of(context))
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val loops = LineLoops.strip(group.pages.size)
        val white = LineWords.white.of(context)
        val sign = ImageView(context).apply {
            setImageDrawable(LineLoopsDrawable(loops, resources.displayMetrics.density,
                white, LineWords.gold.of(context), white, white))
            contentDescription = context.getString(R.string.line_open_group, group.title)
            lineBox(contentDescription)
            setOnClickListener { group.open() }
        }
        row.addView(sign, LinearLayout.LayoutParams(dp(48), dp(48)))
        for (tab in group.pages) {
            val chosen = group.active == tab.id
            val text = context.lineWords(tab.label, LineType(17f, 22f, 600, serif = true),
                if (chosen) LineWords.onGold else LineWords.white).apply {
                gravity = Gravity.CENTER
                maxWidth = dp(240)
                minimumWidth = dp(48)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                isSelected = chosen
                setPadding(dp(18), 0, dp(18), 0)
                background = if (chosen) context.lineShape(LineFill.fieldButtonLight, 24)
                    else context.lineShape(null, 24, LineEdge.seaChipEdge)
                setOnClickListener { group.select(tab.id) }
            }
            row.addView(text, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(8) })
            if (chosen) text.post { if (text.isShown) scrollTo((text.left - dp(68)).coerceAtLeast(0), 0) }
        }
        group.add?.let { add ->
            val plus = context.lineIconButton(context.getText(R.string.line_add_page), CoreR.drawable.line_icon_plus,
                tint = LineWords.white, onTap = add)
            plus.background = context.lineShape(null, 24, LineEdge.seaChipEdge)
            row.addView(plus, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        }
        addView(row)
    }
}
