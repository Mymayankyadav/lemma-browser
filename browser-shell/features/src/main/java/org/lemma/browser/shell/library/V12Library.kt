// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12Text

/**
 * B43 VP04: the v12 library screens (frames native-history, native-bookmarks, native-bookmark-reading,
 * v9-b13-downloads). Rows sit in cards (surface, hairline edge, radius 16) that open with the group's heading
 * (16/675, frame `.br-list-region > .br-h2`); rows are 56 high with a 36 tile, the title 16/630 over the detail 12.
 */
internal object V12Library {
    const val CARD_RADIUS = 16
    const val CARD_GAP = 16
    const val CARD_INSET = 16
    const val ROW = 56
    const val TILE = 36
    const val TILE_RADIUS = 10
    const val TILE_ICON = 18
    const val TITLE_SP = 16f
    const val TITLE_WEIGHT = 630
    const val DETAIL_SP = 12f
    const val HEADING_SP = 16f
    const val HEADING_WEIGHT = 675
    const val BAR_PHONE = 56
    const val BAR_WIDE = 64
    const val TITLE_BAR_SP = 17f
    const val PARENT_SP = 12f
    const val SEARCH_HEIGHT = 48

    /** Which edges of a card a row draws: a row that starts a card rounds its top, the last one its bottom. */
    fun edges(rows: List<LibraryRow>, position: Int): Pair<Boolean, Boolean> {
        val row = rows[position]
        val previous = rows.getOrNull(position - 1)
        val next = rows.getOrNull(position + 1)
        val first = row is LibraryRow.Heading || previous !is LibraryRow.Item && previous !is LibraryRow.Heading
        val last = next !is LibraryRow.Item
        return first to last
    }
}

/**
 * One row's share of a card: the surface fill and hairline edge, rounded only where the card starts or ends,
 * with a hairline between rows. The parts of the edge that belong to the neighbours are drawn past the bounds
 * and clipped, so stacked rows read as one card.
 */
internal class V12CardRowDrawable(
    palette: V12Palette,
    private val first: Boolean,
    private val last: Boolean,
    private val radius: Float,
    private val stroke: Int,
    /** Transparent space above a card's first row: the gap between cards (frame `.br-stack`, 16). */
    private val topGap: Int = 0,
) : Drawable() {
    private val card = GradientDrawable().apply {
        setColor(palette.surface)
        setStroke(stroke, palette.hairline)
        cornerRadius = radius
    }
    private val line = Paint().apply { color = palette.hairline }

    override fun draw(canvas: Canvas) {
        val area = android.graphics.Rect(bounds).apply { top += topGap }
        val reach = radius.toInt() + stroke + 1
        card.setBounds(area.left, if (first) area.top else area.top - reach, area.right, if (last) area.bottom else area.bottom + reach)
        canvas.save()
        canvas.clipRect(area)
        card.draw(canvas)
        if (!last) canvas.drawRect(
            (area.left + stroke).toFloat(), (area.bottom - stroke).toFloat(),
            (area.right - stroke).toFloat(), area.bottom.toFloat(), line,
        )
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        card.alpha = alpha
        line.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        card.colorFilter = colorFilter
        line.colorFilter = colorFilter
    }

    @Deprecated("Drawable opacity")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** The card row with the v12 press ripple. */
internal fun Context.v12CardRow(palette: V12Palette, first: Boolean, last: Boolean, topGap: Int = 0): Drawable =
    V12CardRowDrawable(palette, first, last, dp(V12Library.CARD_RADIUS).toFloat(), maxOf(1, dp(1)), topGap)

/** A card's top gap: 8 above the first card on the page, 16 between cards. */
internal fun Context.v12CardGap(position: Int): Int = dp(if (position == 0) 8 else V12Library.CARD_GAP)

/** The row's press ripple with the 36 tile drawn at its start (frame `.br-row`: padding 8 12, gap 12). */
internal fun Context.v12RowPress(palette: V12Palette, icon: V12Icon?): Drawable {
    val press = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
    if (icon == null) return press
    val size = dp(V12Library.TILE)
    return LayerDrawable(arrayOf(press, v12RowTile(palette, icon))).apply {
        setLayerGravity(1, Gravity.START or Gravity.CENTER_VERTICAL)
        setLayerSize(1, size, size)
        setLayerInsetStart(1, dp(12))
    }
}

/** Frame `.br-favicon`: a 36 tile (radius 10) on the accent tint with the row's glyph in accent. */
internal fun Context.v12RowTile(palette: V12Palette, icon: V12Icon): Drawable {
    val size = dp(V12Library.TILE)
    val inset = (size - dp(V12Library.TILE_ICON)) / 2
    return LayerDrawable(arrayOf(
        GradientDrawable().apply {
            setColor(palette.accentSoft)
            cornerRadius = dp(V12Library.TILE_RADIUS).toFloat()
            setSize(size, size)
        },
        when (icon) {
            V12Icon.LAYERS, V12Icon.LIST, V12Icon.PLAY, V12Icon.HELP ->
                V12LibraryGlyph(icon, if (icon == V12Icon.HELP) palette.danger else if (icon == V12Icon.LAYERS) palette.accent else palette.muted)
            else -> V12IconDrawable(this, icon, palette.accent, dp(V12Library.TILE_ICON))
        },
    )).apply {
        setLayerInset(1, inset, inset, inset, inset)
        setBounds(0, 0, size, size)
    }
}

/** Frame `.br-search-field`: the sunken 48 pill with the search glyph and a muted hint. */
internal fun EditText.v12SearchField(palette: V12Palette, outlined: Boolean = false) {
    background = GradientDrawable().apply {
        if (outlined) {
            // native-history: a surface field with a border and a 14 dp radius, always shown under "Recent visits".
            setColor(palette.surface)
            setStroke(context.dp(1), palette.border)
            cornerRadius = context.dp(14).toFloat()
        } else {
            setColor(palette.sunken)
            cornerRadius = context.dp(V12Library.SEARCH_HEIGHT / 2).toFloat()
        }
    }
    v12Text(palette.text, 16f)
    setHintTextColor(palette.muted)
    minimumHeight = context.dp(V12Library.SEARCH_HEIGHT)
    minHeight = context.dp(V12Library.SEARCH_HEIGHT)
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    inputType = inputType or InputType.TYPE_TEXT_VARIATION_FILTER
    setPaddingRelative(context.dp(14), 0, context.dp(16), 0)
    val glyph = V12IconDrawable(context, V12Icon.SEARCH, palette.muted, context.dp(20))
    setCompoundDrawablesRelative(glyph.apply { setBounds(0, 0, intrinsicWidth, intrinsicHeight) }, null, null, null)
    compoundDrawablePadding = context.dp(10)
}

/** Frame native-bookmark-reading's filter chips: accent-soft with accent ink when chosen, outlined otherwise. */
internal fun android.widget.CompoundButton.v12ChoiceChip(palette: V12Palette) {
    buttonDrawable = null
    fun pill(fill: Int, edge: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = context.dp(18).toFloat()
        if (edge != fill) setStroke(maxOf(1, context.dp(1)), edge)
    }
    val shape = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), pill(palette.accentSoft, palette.accentSoft))
        addState(intArrayOf(), pill(palette.surface, palette.border))
    }
    // The chip keeps a 48 dp target.
    background = RippleDrawable(ColorStateList.valueOf(palette.ripple),
        android.graphics.drawable.InsetDrawable(shape, 0, context.dp(4), 0, context.dp(4)), null)
    v12Text(palette.text, 14f, 600)
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(palette.accentInk, palette.text)))
    gravity = Gravity.CENTER
    minHeight = context.dp(48)
    minimumHeight = context.dp(48)
    setPaddingRelative(context.dp(14), 0, context.dp(14), 0)
}

/** A card's heading (frame `.br-list-region > .br-h2`, padding 12 12 4). */
internal fun TextView.v12CardHeading(palette: V12Palette) {
    v12Text(palette.text, V12Library.HEADING_SP, V12Library.HEADING_WEIGHT)
    setPaddingRelative(context.dp(16), context.dp(12), context.dp(16), context.dp(4))
    minHeight = 0
}


/** Library-specific glyphs; the shared chrome icons keep their existing meaning elsewhere. */
private class V12LibraryGlyph(private val icon: V12Icon, ink: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        fun line(vararg coordinates: Float) {
            val path = Path().apply {
                moveTo(coordinates[0], coordinates[1])
                for (i in 2 until coordinates.size step 2) lineTo(coordinates[i], coordinates[i + 1])
            }
            canvas.drawPath(path, paint)
        }
        when (icon) {
            V12Icon.LAYERS -> line(3f, 19f, 3f, 6f, 10f, 6f, 12f, 8f, 21f, 8f, 21f, 19f, 3f, 19f)
            V12Icon.LIST -> {
                line(5f, 3f, 14f, 3f, 19f, 8f, 19f, 21f, 5f, 21f, 5f, 3f)
                line(14f, 3f, 14f, 8f, 19f, 8f)
                line(8f, 12f, 16f, 12f)
                line(8f, 16f, 16f, 16f)
            }
            V12Icon.PLAY -> {
                canvas.drawRoundRect(3f, 3f, 21f, 21f, 2f, 2f, paint)
                line(7f, 3f, 7f, 21f)
                line(17f, 3f, 17f, 21f)
                for (y in listOf(9f, 15f)) {
                    line(3f, y, 7f, y)
                    line(17f, y, 21f, y)
                }
            }
            V12Icon.HELP -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                line(12f, 7f, 12f, 13f)
                canvas.drawPoint(12f, 16f, paint)
            }
            else -> Unit
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
