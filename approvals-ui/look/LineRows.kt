// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.lemma.browser.core.R
import java.util.Locale

object LineRows {
    enum class Style(val high: Int) { SHEET(62), SECOND(54), SETTINGS(58), LIST(65) }

    fun letter(context: Context, site: String): View {
        val host = site.removePrefix("www.")
        val colour = listOf(LineFill.seaPale, LineFill.brickPale, LineFill.neelPale, LineFill.marigoldPale,
            LineFill.tint, LineFill.mint, LineFill.lotus)[Math.floorMod(site.hashCode(), 7)]
        return context.lineWords(host.firstOrNull { it.isLetterOrDigit() }?.toString()?.uppercase(Locale.ROOT).orEmpty(),
            LineTypes.title).apply {
            background = context.lineShape(colour, 21)
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    fun row(
        context: Context, title: CharSequence, detail: CharSequence? = null, icon: Int? = null,
        style: Style = Style.SHEET, face: View? = null, end: View? = null,
        tint: LineColour = LineWords.words, fill: LineColour = LineFill.tint,
        onTap: (() -> Unit)? = null,
    ) = context.row().apply {
        lineBox(title)
        val list = style == Style.LIST
        minimumHeight = context.lineDp(if (detail == null || list) style.high else 66)
        if (face != null || icon != null) {
            val size = context.lineDp(if (list) 42 else 44)
            val disc = face ?: FrameLayout(context).apply {
                background = context.lineShape(fill, 22)
                val sign = context.lineIcon(checkNotNull(icon), 23, tint).lineBox("icon of $title")
                val side = context.lineDp(23)
                addView(sign, FrameLayout.LayoutParams(side, side, Gravity.CENTER))
            }
            addView(disc, LinearLayout.LayoutParams(size, size).apply { marginEnd = context.lineDp(14) })
        }
        val column = context.column().apply {
            inset(0, if (detail != null) 8 else 4)
            addView(context.lineWords(title, if (list) LineType(18f, 22f, 580) else LineTypes.row, tint).apply {
                maxLines = 5
                ellipsize = TextUtils.TruncateAt.END
            }, full())
            if (detail != null) addView(context.lineWords(detail, LineTypes.second, LineWords.quiet), full())
        }
        addView(column, weight())
        if (end != null) addView(end)
        if (onTap != null) tap(tint, onTap)
    }

    fun fact(context: Context, key: CharSequence, value: CharSequence) = context.row().apply {
        minimumHeight = context.lineDp(42)
        addView(context.lineWords(key, LineType(16f, 23f), LineWords.quiet), weight())
        addView(context.lineWords(value, LineType(17f, 23f, 600)).apply { gravity = Gravity.END }, weight())
    }

    fun heading(context: Context, title: CharSequence, back: () -> Unit, vararg actions: View) = context.row().apply {
        inset(8, 0)
        addView(context.lineIconButton(context.getString(R.string.line_back), R.drawable.line_icon_back, 26, onTap = back))
        addView(context.lineWords(title, LineTypes.page, balanced = true).apply { inset(4, 0) }, weight())
        actions.forEach { addView(it) }
    }

    /** A missing row has neither a divider nor a gap. */
    fun list(context: Context, rows: List<View?>) = context.column().apply {
        rows.filterNotNull().forEachIndexed { index, item ->
            if (index != 0) addView(View(context).apply { setBackgroundColor(LineEdge.line.of(context)) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.lineDp(1)))
            addView(item, full())
        }
    }
}
