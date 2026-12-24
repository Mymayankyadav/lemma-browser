// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

/** The page's captured geometry stays untouched. Only the toolbar intercepts touches. */
internal class LineDrawTools(
    context: Context,
    status: TextView,
    retry: Button,
    leave: Button,
    ask: Button,
    undo: () -> Unit,
    choose: (DrawingTool) -> Unit,
    ink: (Int) -> Unit,
) : LinearLayout(context) {
    private val tools = linkedMapOf<DrawingTool, View>()
    private val inks = linkedMapOf<Int, View>()

    init {
        orientation = VERTICAL
        isClickable = true
        setBackgroundColor(LineFill.raised.of(context))
        setPadding(context.lineDp(12), context.lineDp(8), context.lineDp(12), context.lineDp(12))
        val pens = LinearLayout(context)
        fun tool(which: DrawingTool?, label: Int, icon: Int?) {
            val control = if (icon == null) context.lineWords("T", LineTypes.section, LineWords.white).apply {
                gravity = Gravity.CENTER
            } else context.lineIcon(icon, 24, LineWords.white)
            val target = android.widget.FrameLayout(context).apply {
                minimumWidth = context.lineDp(48)
                minimumHeight = context.lineDp(52)
                isFocusable = true
                contentDescription = context.getText(label)
                addView(control, android.widget.FrameLayout.LayoutParams(context.lineDp(26), context.lineDp(26), Gravity.CENTER))
                setOnClickListener { if (which == null) undo() else choose(which) }
            }
            pens.addView(target, LayoutParams(context.lineDp(48), context.lineDp(52), 1f))
            if (which != null) tools[which] = target
        }
        tool(DrawingTool.PEN, R.string.line_draw_pen, Signs.drawable.line_icon_pencil)
        tool(DrawingTool.HIGHLIGHTER, R.string.b35_highlighter, Signs.drawable.line_tool_marker)
        tool(DrawingTool.BOX, R.string.b35_box, Signs.drawable.line_tool_box)
        tool(DrawingTool.ARROW, R.string.b35_arrow, Signs.drawable.line_tool_arrow)
        tool(DrawingTool.TEXT, R.string.b35_text, null)
        tool(DrawingTool.ERASER, R.string.b35_eraser, Signs.drawable.line_icon_eraser)
        tool(null, R.string.b35_undo, Signs.drawable.line_icon_undo)
        addView(HorizontalScrollView(context).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(pens)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        status.lineAppearance(LineTypes.second, LineWords.white)
        addView(status)
        fun Button.style(primary: Boolean) {
            minimumHeight = context.lineDp(50)
            minHeight = minimumHeight
            minWidth = context.lineDp(48)
            isAllCaps = false
            isSingleLine = false
            maxLines = Int.MAX_VALUE
            ellipsize = null
            setPadding(context.lineDp(10), context.lineDp(8), context.lineDp(10), context.lineDp(8))
            lineAppearance(if (primary) LineTypes.button else LineTypes.smallButton,
                if (primary) LineWords.onGold else LineWords.white)
            background = if (primary) context.lineShape(LineFill.marigold, 25)
                else context.lineShape(null, 25, LineEdge.whiteEdge)
        }
        retry.style(false)
        addView(retry)
        leave.setText(R.string.line_draw_leave)
        leave.style(false)
        ask.style(true)
        val colours = LinearLayout(context)
        listOf(R.string.line_draw_red, R.string.line_draw_sea, R.string.line_draw_white).forEachIndexed { i, label ->
            val value = palette[i]
            val swatch = View(context).apply {
                isFocusable = true
                contentDescription = context.getText(label)
                setOnClickListener { ink(value) }
            }
            inks[value] = swatch
            colours.addView(swatch, LayoutParams(context.lineDp(48), context.lineDp(48)))
        }
        val stack = resources.configuration.screenWidthDp < 360 || context.lineLarge
        if (stack) addView(colours, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (!stack) addView(colours)
            addView(leave, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.1f).apply { marginStart = context.lineDp(8) })
            addView(ask, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.lineDp(8) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.lineDp(8) })
    }

    fun select(tool: DrawingTool, colour: Int) {
        tools.forEach { (kind, target) ->
            target.isSelected = tool == kind
            target.background = if (target.isSelected) InsetDrawable(context.lineShape(LineFill.raisedDisc, 22),
                context.lineDp(4)) else null
        }
        inks.forEach { (value, target) ->
            target.isSelected = colour == value
            fun circle(tone: Int, inset: Int) = InsetDrawable(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(tone)
            }, context.lineDp(inset))
            target.background = if (target.isSelected) LayerDrawable(arrayOf(
                circle(Color.WHITE, 4), circle(LineFill.raised.of(context), 7), circle(value, 10),
            )) else circle(value, 10)
        }
    }

    companion object {
        // The owner sees exactly the same ink that is painted into the shared drawing.
        val palette = listOf(LineFill.hibiscus.day, LineFill.inkSea.day, Color.WHITE)
    }
}
