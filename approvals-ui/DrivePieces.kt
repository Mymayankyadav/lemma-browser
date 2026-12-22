// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R
import kotlin.math.ceil
import kotlin.math.roundToInt

/*
 * B59: the few pieces the Drive v7 frames are built from. They only draw: a view's text, its description and its click
 * listener stay with the surface that made it.
 */

enum class DriveIcon(val resource: Int) {
    LOCK(R.drawable.drive_icon_lock), PRIVATE(R.drawable.drive_icon_eye_off), PERSONAL(R.drawable.drive_icon_person),
    CHECK(R.drawable.drive_icon_check), CLOSE(R.drawable.drive_icon_close), PLUS(R.drawable.drive_icon_plus),
    CLOCK(R.drawable.drive_icon_clock), COPY(R.drawable.drive_icon_copy), CHEVRON(R.drawable.drive_icon_chevron),
    FILE(R.drawable.drive_icon_file), SHIELD(R.drawable.drive_icon_shield), SPARK(R.drawable.drive_icon_spark),
    TABS(R.drawable.drive_icon_tabs), SEND(R.drawable.drive_icon_arrow_up), MENTION(R.drawable.drive_icon_mention),
}

fun Context.drivePx(value: Number): Int = (value.toFloat() * resources.displayMetrics.density).roundToInt()

/** [icon] tinted [color] with its bounds set to [size] dp, ready for a compound drawable or a canvas. */
fun Context.driveIcon(icon: DriveIcon, color: Int, size: Number): Drawable =
    checkNotNull(getDrawable(icon.resource)).mutate().apply {
        setTint(color)
        setBounds(0, 0, drivePx(size), drivePx(size))
    }

fun Context.driveShape(fill: Int, radius: Number, line: Int? = null, width: Number = 1): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius.toFloat() * resources.displayMetrics.density
        if (line != null) setStroke(maxOf(1, drivePx(width)), line)
    }

enum class DriveFace { BODY, BOLD, DISPLAY }

fun TextView.driveText(color: Int, sp: Float, face: DriveFace = DriveFace.BODY) {
    setTextColor(color)
    textSize = sp
    typeface = resources.getFont(when (face) {
        DriveFace.BODY -> R.font.lemma_drive_body_regular
        DriveFace.BOLD -> R.font.lemma_drive_body_semibold
        DriveFace.DISPLAY -> R.font.lemma_drive_display_medium
    })
}

/** A full-width child of a vertical list with [top] dp above it. */
fun Context.driveBelow(top: Number, height: Int = WRAP_CONTENT) =
    LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = drivePx(top) }

/** The rounded card of the frames; [line] at 1.5 dp marks a request that waits for the owner. */
fun LinearLayout.driveCardShape(fill: Int, line: Int, strong: Boolean = false) {
    orientation = LinearLayout.VERTICAL
    background = context.driveShape(fill, 18, line, if (strong) 1.5f else 1)
    setPadding(context.drivePx(16), context.drivePx(16), context.drivePx(16), context.drivePx(16))
}

/** A pill with an optional icon: a profile, a state or a short label. */
fun TextView.driveBadge(tone: DriveTone, icon: DriveIcon? = null, sp: Float = 13f) {
    driveText(tone.ink, sp, DriveFace.BOLD)
    background = context.driveShape(tone.fill, 99, tone.line.takeIf { it != tone.fill })
    minHeight = context.drivePx(28)
    gravity = Gravity.CENTER_VERTICAL
    setPaddingRelative(context.drivePx(if (icon == null) 12 else 9), context.drivePx(3), context.drivePx(12), context.drivePx(3))
    compoundDrawablePadding = context.drivePx(6)
    setCompoundDrawablesRelative(icon?.let { context.driveIcon(it, tone.ink, 16) }, null, null, null)
}

/** The square icon box beside a person, a file or a step. */
fun Context.driveBox(icon: DriveIcon, tone: DriveTone, size: Number = 38, glyph: Number = 20): ImageView = ImageView(this).apply {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    background = driveShape(tone.fill, size.toFloat() * 0.3f, tone.line.takeIf { it != tone.fill })
    setImageDrawable(driveIcon(icon, tone.ink, glyph))
    scaleType = ImageView.ScaleType.FIT_CENTER
    val inset = (drivePx(size) - drivePx(glyph)) / 2
    setPadding(inset, inset, inset, inset)
    layoutParams = LinearLayout.LayoutParams(drivePx(size), drivePx(size))
}

fun Context.driveRule(color: Int): View = View(this).apply {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    setBackgroundColor(color)
    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, drivePx(1)))
}

/** A tinted note with its icon at the start: the clock, lock and warning notes of the frames. */
fun TextView.driveNote(tone: DriveTone, icon: DriveIcon?) {
    driveText(tone.ink, 14.5f)
    background = context.driveShape(tone.fill, 16)
    setPaddingRelative(context.drivePx(16), context.drivePx(13), context.drivePx(16), context.drivePx(13))
    setLineSpacing(0f, 1.1f)
    gravity = Gravity.CENTER_VERTICAL
    compoundDrawablePadding = context.drivePx(14)
    setCompoundDrawablesRelative(icon?.let { context.driveIcon(it, tone.ink, 20) }, null, null, null)
}

enum class DriveButtonKind { PRIMARY, OUTLINED, SOFT, DANGER, PRIVATE, QUIET }

fun DriveTones.button(kind: DriveButtonKind): DriveTone = when (kind) {
    DriveButtonKind.PRIMARY -> DriveTone(accent, onAccent)
    DriveButtonKind.OUTLINED -> DriveTone(card, text, border)
    DriveButtonKind.SOFT -> DriveTone(berry.fill, berry.ink)
    DriveButtonKind.DANGER -> DriveTone(card, danger, border)
    DriveButtonKind.PRIVATE -> DriveProfileTones.private.solid
    DriveButtonKind.QUIET -> DriveTone(Color.TRANSPARENT, berry.ink)
}

/** A pill button 50 dp high. The icon is drawn beside the centred label, so the label's text is the action alone. */
class DriveButton(context: Context) : Button(context) {
    private var icon: Drawable? = null
    private var gap = 0

    fun look(tones: DriveTones, kind: DriveButtonKind, icon: DriveIcon? = null) = look(tones.button(kind), tones, icon)

    fun look(tone: DriveTone, tones: DriveTones, icon: DriveIcon? = null, height: Int = 50) {
        driveText(tone.ink, 16f, DriveFace.BOLD)
        isAllCaps = false
        gravity = Gravity.CENTER
        stateListAnimator = null
        elevation = 0f
        includeFontPadding = false
        minHeight = context.drivePx(maxOf(48, height))
        minimumHeight = minHeight
        minWidth = context.drivePx(48)
        minimumWidth = minWidth
        fun pill(fill: Int, line: Int?) = context.driveShape(fill, 99, line)
        val shown = pill(tone.fill, tone.line.takeIf { it != tone.fill })
        background = RippleDrawable(ColorStateList.valueOf((tone.ink and 0x00FFFFFF) or 0x24000000), StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), pill(if (Color.alpha(tone.fill) == 0) tone.fill else tones.sunken, null))
            addState(intArrayOf(), shown)
        }, pill(Color.WHITE, null))
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(tones.muted, tone.ink)))
        this.icon = icon?.let { context.driveIcon(it, tone.ink, 20) }
        gap = if (icon == null) 0 else context.drivePx(30)
        setPadding(context.drivePx(22) + gap, context.drivePx(8), context.drivePx(22), context.drivePx(8))
    }

    /** Under a tab tile, where the column is narrow. */
    fun narrow() {
        textSize = 14f
        setPadding(context.drivePx(8) + gap, context.drivePx(6), context.drivePx(8), context.drivePx(6))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val glyph = icon ?: return
        val shown = layout ?: return
        val left = (0 until shown.lineCount).minOfOrNull { shown.getLineLeft(it) } ?: return
        canvas.save()
        canvas.translate(scrollX + compoundPaddingLeft + left - gap, scrollY + (height - glyph.bounds.height()) / 2f)
        glyph.alpha = if (isEnabled) 255 else 128
        glyph.draw(canvas)
        canvas.restore()
    }
}

/** A control the frames draw as an icon alone. Its text is the action's name, for TalkBack; only the icon is drawn. */
class DriveIconButton(context: Context, icon: DriveIcon, tint: Int, size: Int = 20,
                      private val fill: Int? = null, private val round: Int = 40) : Button(context) {
    private val glyph = context.driveIcon(icon, tint, size)
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isAllCaps = false
        stateListAnimator = null
        elevation = 0f
        minHeight = context.drivePx(48)
        minWidth = minHeight
        minimumHeight = minHeight
        minimumWidth = minHeight
        setPadding(0, 0, 0, 0)
        setTextColor(tint)
        background = RippleDrawable(ColorStateList.valueOf((tint and 0x00FFFFFF) or 0x24000000), null, context.driveShape(Color.WHITE, 99))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(
        resolveSize(minimumWidth, widthMeasureSpec), resolveSize(minimumHeight, heightMeasureSpec))

    override fun onDraw(canvas: Canvas) {
        val shown = if (isEnabled) 255 else 115
        fill?.let {
            ground.color = it
            ground.alpha = Color.alpha(it) * shown / 255
            canvas.drawCircle(width / 2f, height / 2f, context.drivePx(round) / 2f, ground)
        }
        canvas.save()
        canvas.translate((width - glyph.bounds.width()) / 2f, (height - glyph.bounds.height()) / 2f)
        glyph.alpha = shown
        glyph.draw(canvas)
        canvas.restore()
    }
}

/** Splits "Label · value · more" at its first separator, or null when the text is one plain sentence. */
fun driveFact(text: CharSequence): Pair<String, String>? {
    val at = text.indexOf(DRIVE_SEPARATOR)
    if (at <= 0 || at + DRIVE_SEPARATOR.length >= text.length) return null
    return text.substring(0, at) to text.substring(at + DRIVE_SEPARATOR.length)
}

const val DRIVE_SEPARATOR = " · "

/** The same words with the wider gaps the frames set around the dot. For drawing only; a view's text keeps single spaces. */
internal fun String.spaced(): String = replace(DRIVE_SEPARATOR, "  ·  ")

private class DriveDotGap : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) { paint.letterSpacing += 0.14f }
    override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
}

/** The same words for a line of text: every character stays, only the dot or stroke between two parts gets air. */
fun String.driveDots(): CharSequence {
    val gaps = Regex(" [·/] ").findAll(this).map { it.range }.toList()
    if (gaps.isEmpty()) return this
    return SpannableString(this).apply {
        gaps.forEach { setSpan(DriveDotGap(), it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }
}

/** A view that draws its one sentence in parts. Together the parts say all of it; the checks compare them with the text. */
interface DriveDrawnParts {
    val drawnParts: List<Layout>
}

/**
 * One fact, "File · transcript.pdf · version 1", drawn as the frames draw it: the label at the start and the value bold
 * at the end. The view's text stays the whole sentence, so TalkBack reads one item and an updated text is redrawn. When
 * the two do not fit on a line the value wraps in its column, or goes under the label; it is never cut.
 */
class DriveFactView(context: Context, private val tones: DriveTones, private val valueOnly: Boolean = false) : TextView(context),
    DriveDrawnParts {
    private var label: StaticLayout? = null
    private var value: StaticLayout? = null
    private var stacked = false
    /** The label is missing where the frames show the value alone, as in "14 minutes left". */
    override val drawnParts: List<Layout> get() = listOfNotNull(label, value)
    /** The label when the sentence has no separator: "Drive tabs opened 0". */
    var lead: String? = null
    var valueColor: Int = tones.text
        set(color) { field = color; requestLayout(); invalidate() }

    init {
        driveText(tones.muted, 15f)
        includeFontPadding = false
        if (!valueOnly) setPadding(0, context.drivePx(5), 0, context.drivePx(5))
    }

    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, after: Int) {
        super.onTextChanged(text, start, before, after)
        requestLayout()
        invalidate()
    }

    private fun paints(): Pair<TextPaint, TextPaint> = TextPaint(paint).apply { color = currentTextColor } to TextPaint(paint).apply {
        color = if (valueOnly) currentTextColor else valueColor
        if (!valueOnly) typeface = resources.getFont(R.font.lemma_drive_body_semibold)
    }

    private fun layout(text: String, paint: TextPaint, width: Int, end: Boolean) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, maxOf(1, width))
            .setAlignment(if (end) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false).setLineSpacing(0f, 1.1f).build()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        label = null
        value = null
        val named = lead?.takeIf { text.startsWith("$it ") }?.let { it to text.substring(it.length + 1) }
        val fact = named ?: driveFact(text) ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val (labelPaint, valuePaint) = paints()
        val inset = paddingLeft + paddingRight
        val space = context.drivePx(16)
        val labelWidth = if (valueOnly) 0 else ceil(labelPaint.measureText(fact.first)).toInt()
        val shown = fact.second.spaced()
        val valueWidth = ceil(valuePaint.measureText(shown)).toInt()
        val natural = inset + valueWidth + if (valueOnly) 0 else labelWidth + space
        val given = MeasureSpec.getSize(widthMeasureSpec)
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> given
            MeasureSpec.AT_MOST -> if (valueOnly) minOf(natural, given) else given
            else -> natural
        }
        val inner = maxOf(1, width - inset)
        val column = if (valueOnly) inner else inner - labelWidth - space
        val longestWord = fact.second.split(' ').maxOf { ceil(valuePaint.measureText(it)).toInt() }
        stacked = !valueOnly && valueWidth > column && (column < inner / 2 || longestWord > column)
        if (!valueOnly) label = layout(fact.first, labelPaint, if (stacked) inner else labelWidth + 1, false)
        value = layout(shown, valuePaint, if (stacked) inner else column, end = !stacked)
        val labelHeight = label?.height ?: 0
        val content = if (stacked) labelHeight + context.drivePx(2) + value!!.height else maxOf(labelHeight, value!!.height)
        setMeasuredDimension(width, resolveSize(maxOf(content + paddingTop + paddingBottom, minimumHeight), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val shown = value ?: return super.onDraw(canvas)
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        label?.draw(canvas)
        if (stacked) canvas.translate(0f, label!!.height + context.drivePx(2).toFloat())
        else canvas.translate((width - paddingLeft - paddingRight - shown.width).toFloat(), 0f)
        shown.draw(canvas)
        canvas.restore()
    }
}

/** Lays its children on one line when their text fits, and stacks them full width when it does not (large text, 320 dp). */
class DriveRow(context: Context, private val kind: Kind, private val gap: Int = 10) : ViewGroup(context) {
    enum class Kind {
        /** The first control keeps its own width and the last takes the rest: Deny, Unlock to send. */
        LEAD,
        /** Equal widths: the answers to a question. */
        EQUAL,
        /** One at each end, never stretched: a card's caption and its time left. */
        SPREAD,
    }

    private var line = true

    private fun shown() = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val views = shown()
        views.forEach { it.measure(free, free) }
        val space = context.drivePx(gap)
        val gaps = space * maxOf(0, views.size - 1)
        val natural = views.map { it.measuredWidth }
        val needed = natural.sum() + gaps
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) needed else MeasureSpec.getSize(widthMeasureSpec)
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(maxOf(0, size), MeasureSpec.EXACTLY)
        val equal = if (views.isEmpty()) 0 else (width - gaps) / views.size
        line = views.size < 2 || if (kind == Kind.EQUAL) natural.all { it <= equal } else needed <= width
        views.forEachIndexed { index, view ->
            val size = when {
                kind == Kind.SPREAD -> if (line) minOf(view.measuredWidth, width) else width
                !line || views.size == 1 -> width
                kind == Kind.EQUAL -> equal
                index == views.lastIndex -> width - gaps - natural.dropLast(1).sum()
                else -> natural[index]
            }
            view.measure(if (kind == Kind.SPREAD) MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST) else exactly(size), free)
        }
        val tallest = views.maxOfOrNull { it.measuredHeight } ?: 0
        if (line && kind != Kind.SPREAD) views.filter { it.measuredHeight < tallest }.forEach { it.measure(exactly(it.measuredWidth), exactly(tallest)) }
        val stackGap = if (kind == Kind.SPREAD) context.drivePx(4) else space
        val height = if (line) tallest else views.sumOf { it.measuredHeight } + stackGap * maxOf(0, views.size - 1)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val views = shown()
        val space = context.drivePx(gap)
        val stackGap = if (kind == Kind.SPREAD) context.drivePx(4) else space
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var x = 0
        var y = 0
        views.forEachIndexed { index, view ->
            val start = if (line && kind == Kind.SPREAD && index > 0) width - view.measuredWidth else x
            val from = if (rtl) width - start - view.measuredWidth else start
            val at = if (line) (height - view.measuredHeight) / 2 else y
            view.layout(from, at, from + view.measuredWidth, at + view.measuredHeight)
            if (line) x += view.measuredWidth + space else y += view.measuredHeight + stackGap
        }
    }
}

/** An icon box, a bold title over a muted detail, and an optional chevron: people, files and steps. */
fun LinearLayout.driveListRow(box: View?, title: TextView, detail: TextView?, tones: DriveTones, chevron: Boolean = false) {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = context.drivePx(56)
    setPadding(0, context.drivePx(8), 0, context.drivePx(8))
    box?.let { addView(it, (it.layoutParams as LinearLayout.LayoutParams).apply { marginEnd = context.drivePx(13) }) }
    title.driveText(tones.text, 16f, DriveFace.BOLD)
    detail?.driveText(tones.muted, 14f)
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(title)
        detail?.let(::addView)
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    if (chevron) addView(ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setImageDrawable(context.driveIcon(DriveIcon.CHEVRON, tones.muted, 18))
    }, LinearLayout.LayoutParams(context.drivePx(18), context.drivePx(18)).apply { marginStart = context.drivePx(8) })
}

fun TextView.driveHeading() {
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}

/** [icon] as an image drawable [size] dp wide, for a view that centres its image at its own size. */
fun Context.driveGlyph(icon: DriveIcon, color: Int, size: Number): Drawable =
    android.graphics.drawable.LayerDrawable(arrayOf(driveIcon(icon, color, size))).apply { setLayerSize(0, drivePx(size), drivePx(size)) }
