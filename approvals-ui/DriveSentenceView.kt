// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.widget.Button
import android.widget.TextView
import org.lemma.browser.core.R
import kotlin.math.ceil

/** How the two halves of a "First · rest" sentence are drawn; see [DriveSentence]. */
data class DriveSentenceLook(
    val first: Int, val rest: Int,
    val firstSp: Float = 16f, val restSp: Float = 14f, val face: DriveFace = DriveFace.BOLD,
    /** dp between the two halves. */
    val gap: Float = 2f,
    /** The first half as a badge: a tab's profile. */
    val badge: DriveTone? = null, val badgeIcon: DriveIcon? = null,
    /** A square at the start with an icon or a number. */
    val box: DriveTone? = null, val boxIcon: DriveIcon? = null, val boxText: String? = null, val boxSize: Float = 38f,
    /** A bare icon at the start, [boxSize] dp wide, when there is no [box] fill. */
    val centered: Boolean = false,
)

/**
 * Draws one whole sentence as the frames' two-line block: the part before the first separator over the rest. The host
 * view keeps the sentence as its text, so its label, its TalkBack reading and later text changes are untouched, and both
 * halves wrap instead of being cut.
 */
internal class DriveSentence(private val context: Context, private val look: DriveSentenceLook) {
    private var first: StaticLayout? = null
    private var rest: StaticLayout? = null
    private var start = 0
    /** A page title beside the badge. It is drawn as it is, never split at a dot of its own. */
    var title: String? = null
        set(value) { field = value; name = null }
    var given: Pair<String, String>? = null
    private var name: StaticLayout? = null
    private var beside = false
    val parts: List<Layout> get() = listOfNotNull(first, name, rest)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun px(value: Float) = value * context.resources.displayMetrics.density
    private fun sp(value: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, value,
        context.resources.displayMetrics)

    private fun paint(size: Float, tint: Int, face: DriveFace) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(size)
        color = tint
        typeface = context.resources.getFont(when (face) {
            DriveFace.BODY -> R.font.lemma_drive_body_regular
            DriveFace.BOLD -> R.font.lemma_drive_body_semibold
            DriveFace.DISPLAY -> R.font.lemma_drive_display_medium
        })
    }

    private fun build(text: String, paint: TextPaint, width: Int) = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, maxOf(1, width)).setIncludePad(false).setLineSpacing(0f, 1.08f)
        .setAlignment(if (look.centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).build()

    private val badgeInset get() = if (look.badge == null) 0f else px(10f)
    private val badgeGlyph get() = if (look.badge == null || look.badgeIcon == null) 0f else px(22f)
    private val badgeHeight get() = px(4f)

    /** Height of the block inside [width] pixels. */
    fun measure(text: CharSequence, width: Int): Int {
        val parts = given ?: driveFact(text) ?: (text.toString() to "")
        start = if (look.boxIcon != null || look.boxText != null) px(look.boxSize + 13f).toInt() else 0
        val column = maxOf(1, width - start)
        val firstPaint = paint(if (look.badge != null) 13f else look.firstSp, look.badge?.ink ?: look.first, look.face)
        val firstRoom = column - (2 * badgeInset + badgeGlyph).toInt()
        first = build(parts.first.spaced(), firstPaint, if (look.badge != null)
            minOf(firstRoom, ceil(firstPaint.measureText(parts.first)).toInt() + 1) else firstRoom)
        name = title?.let { value ->
            val ink = paint(look.firstSp, look.first, DriveFace.BOLD)
            val badge = first!!.width + 2 * badgeInset + badgeGlyph + px(10f)
            val natural = ceil(ink.measureText(value)).toInt() + 1
            beside = natural + badge <= column
            StaticLayout.Builder.obtain(value, 0, value.length, ink, if (beside) natural else column).setIncludePad(false)
                .setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        }
        rest = parts.second.takeIf { it.isNotEmpty() }?.let { build(it.spaced(), paint(look.restSp, look.rest, DriveFace.BODY), column) }
        return maxOf(textHeight(), if (start == 0) 0 else px(look.boxSize).toInt())
    }

    fun naturalWidth(text: CharSequence): Int {
        val parts = given ?: driveFact(text) ?: (text.toString() to "")
        val lead = if (look.boxIcon != null || look.boxText != null) px(look.boxSize + 13f) else 0f
        return ceil(lead + maxOf(paint(look.firstSp, 0, look.face).measureText(parts.first) + 2 * badgeInset + badgeGlyph,
            paint(look.restSp, 0, DriveFace.BODY).measureText(parts.second.spaced()))).toInt()
    }

    private fun firstHeight() = (first?.height ?: 0) + if (look.badge != null) (2 * badgeHeight).toInt() else 0
    private fun headHeight() = name?.let { if (beside) maxOf(it.height, firstHeight()) else it.height + px(5f).toInt() + firstHeight() }
        ?: firstHeight()
    private fun textHeight() = headHeight() + (rest?.let { it.height + px(look.gap).toInt() } ?: 0)

    fun draw(canvas: Canvas, height: Int) {
        val head = first ?: return
        look.box?.let { tone ->
            if (start == 0) return@let
            val size = px(look.boxSize)
            val top = (height - size) / 2f
            fill.color = tone.fill
            canvas.drawRoundRect(0f, top, size, top + size, size * 0.26f, size * 0.26f, fill)
            look.boxIcon?.let { glyph(canvas, context.driveIcon(it, tone.ink, look.boxSize * 0.53f), size / 2f, top + size / 2f) }
            look.boxText?.let { number ->
                val ink = paint(17f, tone.ink, DriveFace.BOLD).apply { textAlign = Paint.Align.CENTER }
                // The number names the tab, so large text may grow it up to its box and no further.
                ink.textSize = minOf(ink.textSize, size * 0.62f, size * 0.8f * ink.textSize / maxOf(1f, ink.measureText(number)))
                canvas.drawText(number, size / 2f, top + size / 2f - (ink.ascent() + ink.descent()) / 2f, ink)
            }
        } ?: look.boxIcon?.let { glyph(canvas, context.driveIcon(it, look.first, look.boxSize), px(look.boxSize) / 2f, height / 2f) }
        canvas.save()
        canvas.translate(start.toFloat(), (height - textHeight()) / 2f)
        canvas.save()
        name?.let {
            it.draw(canvas)
            if (beside) canvas.translate(it.width + px(10f), (headHeight() - firstHeight()) / 2f) else canvas.translate(0f, it.height + px(5f))
        }
        look.badge?.let { tone ->
            fill.color = tone.fill
            val high = firstHeight().toFloat()
            canvas.drawRoundRect(0f, 0f, head.width + 2 * badgeInset + badgeGlyph, high, high / 2f, high / 2f, fill)
            look.badgeIcon?.let { glyph(canvas, context.driveIcon(it, tone.ink, 16), badgeInset + px(7f), high / 2f) }
        }
        canvas.save()
        canvas.translate(badgeInset + badgeGlyph, if (look.badge != null) badgeHeight else 0f)
        head.draw(canvas)
        canvas.restore()
        canvas.restore()
        rest?.let {
            canvas.translate(0f, headHeight() + px(look.gap))
            it.draw(canvas)
        }
        canvas.restore()
    }

    private fun glyph(canvas: Canvas, icon: Drawable, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x - icon.bounds.width() / 2f, y - icon.bounds.height() / 2f)
        icon.draw(canvas)
        canvas.restore()
    }
}

/** A sentence shown as a heading, a list row or a labelled line. */
class DriveSentenceView(context: Context, look: DriveSentenceLook) : TextView(context), DriveDrawnParts {
    private val sentence = DriveSentence(context, look)
    override val drawnParts get() = sentence.parts

    init { includeFontPadding = false }

    /** [words] is the whole sentence; [title] is drawn apart from it, so it goes with the next frame at the latest. */
    internal fun titled(words: String, badge: String, title: String?, rest: String) {
        sentence.given = badge to rest
        sentence.title = title
        text = words
    }

    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, after: Int) {
        super.onTextChanged(text, start, before, after)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inset = paddingLeft + paddingRight
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) sentence.naturalWidth(text) + inset
            else MeasureSpec.getSize(widthMeasureSpec)
        val height = sentence.measure(text, width - inset) + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(maxOf(height, minimumHeight), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        sentence.draw(canvas, height - paddingTop - paddingBottom)
        canvas.restore()
    }
}

/** The same block as a control, centred on a pill: "New Private tab" over "Signed out · No browser memory". */
class DriveSentenceButton(context: Context, look: DriveSentenceLook, tone: DriveTone, side: Int = 22) : Button(context), DriveDrawnParts {
    private val sentence = DriveSentence(context, look)
    override val drawnParts get() = sentence.parts
    private var used = 0

    init {
        isAllCaps = false
        stateListAnimator = null
        elevation = 0f
        gravity = Gravity.CENTER
        includeFontPadding = false
        minHeight = context.drivePx(58)
        minimumHeight = minHeight
        setPadding(context.drivePx(side), context.drivePx(9), context.drivePx(side), context.drivePx(9))
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf((tone.ink and 0x00FFFFFF) or 0x24000000),
            context.driveShape(tone.fill, 29, tone.line.takeIf { it != tone.fill }), context.driveShape(-1, 29))
    }

    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, after: Int) {
        super.onTextChanged(text, start, before, after)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inset = paddingLeft + paddingRight
        val natural = sentence.naturalWidth(text)
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec)
            else if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) natural + inset
            else minOf(natural + inset, MeasureSpec.getSize(widthMeasureSpec))
        used = minOf(natural, width - inset)
        val height = sentence.measure(text, used) + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(maxOf(height, minimumHeight), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate((width - used) / 2f, paddingTop.toFloat())
        sentence.draw(canvas, height - paddingTop - paddingBottom)
        canvas.restore()
    }
}
