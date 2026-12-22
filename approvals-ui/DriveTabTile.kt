// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.R

/**
 * One tab of the task: the profile and number, the preview block, and the state. The button's text is the whole
 * sentence ("Private 2 · Preview hidden · Selected · File located"); the tile draws the same words in their places.
 * There is no picture of a page: a Private tab says that its preview is hidden and a Personal one shows only its icon.
 * The owner's own tab list may give it a page title.
 */
internal class DriveTabTile(context: Context, private val row: DriveGroupRow, private val tones: DriveTones,
                            private val closes: Boolean = false) : Button(context), DriveDrawnParts {
    private val private = row.profile == DriveTabProfile.PRIVATE
    val ink: Int get() = look.ink
    private val look = if (private) DriveProfileTones.private else DriveProfileTones.personal(tones.night)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var state: StaticLayout? = null
    private var badge: StaticLayout? = null
    private var name: StaticLayout? = null
    /** The page title, shown under the preview. It may be taken away at any time, and is then gone from every text at once. */
    var title: String? = null
        set(value) {
            val plain = DriveGroupRow.plainTitle(value)
            if (field == plain) return
            field = plain
            name = null
            say()
            requestLayout()
            invalidate()
        }
    /** What a long press does, for TalkBack. */
    var hint: String? = null
        set(value) { field = value; say() }
    private var hidden: StaticLayout? = null
    override val drawnParts: List<Layout> get() = listOfNotNull(badge, name, hidden, state)
    /** The height of the tallest tile in its row of the grid, so that a longer state does not leave its neighbour short. */
    var rowHeight = 0
        set(value) { if (field != value) { field = value; forceLayout() } }

    init {
        say()
        isAllCaps = false
        minHeight = context.drivePx(56)
        stateListAnimator = null
        elevation = 0f
        val strong = row.selected
        background = RippleDrawable(ColorStateList.valueOf((look.text and 0x00FFFFFF) or 0x24000000),
            context.driveShape(look.bar, 18, if (strong) tones.accent else look.line, if (strong) 2.2f else 1), context.driveShape(-1, 18))
    }

    private fun say() {
        text = row.tileWords(title)
        contentDescription = hint?.let { "$text · $it" }
    }

    private fun px(value: Float) = value * resources.displayMetrics.density
    private fun paint(sp: Float, tint: Int, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        color = tint
        typeface = resources.getFont(if (bold) R.font.lemma_drive_body_semibold else R.font.lemma_drive_body_regular)
    }
    private fun block(value: String, paint: TextPaint, width: Float, center: Boolean = false) =
        StaticLayout.Builder.obtain(value, 0, value.length, paint, maxOf(1, width.toInt())).setIncludePad(false)
            .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).build()

    private val inset get() = px(11f)
    private val head get() = px(12f) + maxOf(badge!!.height.toFloat(), px(19f)) + px(10f)
    private val nameRoom get() = name?.let { it.height + px(9f) } ?: 0f
    private val preview get() = maxOf(px(64f), px(36f) + (hidden?.height ?: 0) + px(8f))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        badge = block(row.badge, paint(14.5f, look.ink, true), width - 2 * inset - px(27f) - if (closes) px(26f) else 0f)
        name = title?.let {
            StaticLayout.Builder.obtain(it, 0, it.length, paint(15.5f, look.text, true), maxOf(1, (width - 2 * px(15f)).toInt()))
                .setIncludePad(false).setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        }
        hidden = row.preview.takeIf { it.isNotEmpty() }?.let { block(it, paint(13.2f, look.ink, false), width - 2 * inset - px(8f), true) }
        state = block(row.state.spaced(), paint(13.8f, if (private) look.ink else look.muted, false), width - 2 * px(15f) - px(14f))
        val high = head + preview + px(12f) + nameRoom + state!!.height + px(15f)
        setMeasuredDimension(width, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
            maxOf(high.toInt(), MeasureSpec.getSize(heightMeasureSpec)) else maxOf(high.toInt(), rowHeight))
    }

    override fun onDraw(canvas: Canvas) {
        val icon = if (private) DriveIcon.PRIVATE else DriveIcon.PERSONAL
        fun glyph(size: Float, x: Float, y: Float) {
            canvas.save()
            canvas.translate(x - px(size) / 2f, y - px(size) / 2f)
            context.driveIcon(icon, look.ink, size).draw(canvas)
            canvas.restore()
        }
        fun at(block: StaticLayout, x: Float, y: Float) {
            canvas.save()
            canvas.translate(x, y)
            block.draw(canvas)
            canvas.restore()
        }
        val top = head
        glyph(19f, inset + px(9f), px(12f) + maxOf(badge!!.height.toFloat(), px(19f)) / 2f)
        at(badge!!, inset + px(27f), px(12f) + maxOf(0f, px(19f) - badge!!.height) / 2f)
        fill.color = look.preview
        canvas.drawRoundRect(inset, top, width - inset, top + preview, px(9f), px(9f), fill)
        val label = hidden
        if (label == null) glyph(28f, width / 2f, top + preview / 2f)
        else {
            glyph(28f, width / 2f, top + (preview - label.height - px(4f)) / 2f)
            at(label, inset + px(4f), top + preview - label.height - px(9f))
        }
        name?.let { at(it, px(15f), top + preview + px(12f)) }
        val line = top + preview + px(12f) + nameRoom
        fill.color = if (row.selected && !private) tones.accent else look.ink
        canvas.drawCircle(px(18f), line + paint(13.8f, 0, false).let { (it.descent() - it.ascent()) / 2f }, px(4f), fill)
        at(state!!, px(29f), line)
    }
}

/** Tiles in as many equal columns as fit, one when the text is large; a row is as high as its tallest cell. */
internal class DriveTileGrid(context: Context) : ViewGroup(context) {
    private var columns = 1
    private var rows = listOf<Int>()

    /** A tile is measured twice, so its cell and the frame around it may not answer from the first pass. */
    private fun fresh(cell: View) {
        cell.forceLayout()
        (cell as? ViewGroup)?.getChildAt(0)?.forceLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val gap = context.drivePx(12)
        val least = context.drivePx(142 * maxOf(1f, resources.configuration.fontScale))
        columns = ((width + gap) / (least + gap)).coerceIn(1, 4)
        val cell = MeasureSpec.makeMeasureSpec((width - gap * (columns - 1)) / columns, MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        rows = (0 until childCount).chunked(columns).map { line ->
            val cells = line.map(::getChildAt)
            val tiles = cells.mapNotNull { ((it as? ViewGroup)?.getChildAt(0) as? ViewGroup)?.getChildAt(0) as? DriveTabTile }
            tiles.forEach { it.rowHeight = 0 }
            cells.forEach { fresh(it); it.measure(cell, free) }
            val tallest = tiles.maxOfOrNull { it.measuredHeight } ?: 0
            tiles.forEach { it.rowHeight = tallest }
            cells.maxOf { fresh(it); it.measure(cell, free); it.measuredHeight }
        }
        setMeasuredDimension(width, resolveSize(rows.sum() + gap * maxOf(0, rows.size - 1), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val gap = context.drivePx(12)
        for (index in 0 until childCount) {
            val view = getChildAt(index)
            val column = (index % columns).let { if (layoutDirection == LAYOUT_DIRECTION_RTL) columns - 1 - it else it }
            val x = column * (view.measuredWidth + gap)
            val y = rows.take(index / columns).sum() + gap * (index / columns)
            view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        }
    }
}
