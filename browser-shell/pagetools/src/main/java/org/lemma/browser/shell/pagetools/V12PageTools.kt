// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CompoundButton
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Fill
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.button
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12PillBackground
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12SlotBackground
import org.lemma.browser.shell.chrome.v12Text

/**
 * B43 VP03: frame v9-b10's reader themes (`.sw .d`, `.s` and `.n`), drawn as tiles in their own colours whatever the
 * app's day or night.
 */
internal object V12ReaderTiles {
    const val DAY_FILL = 0xFFFFFFFF.toInt()
    const val DAY_INK = 0xFF181716.toInt()
    const val SEPIA_FILL = 0xFFEFE3C8.toInt()
    const val SEPIA_INK = 0xFF3B2F1A.toInt()
    const val NIGHT_FILL = 0xFF1F1F1F.toInt()
    const val NIGHT_INK = 0xFFEEEEEE.toInt()

    /** The frame's order: Day, Sepia, Night (the kit's own order stays Day, Night, Sepia). */
    val order = listOf(ReaderTheme.DAY, ReaderTheme.SEPIA, ReaderTheme.NIGHT)

    fun fill(theme: ReaderTheme) = when (theme) {
        ReaderTheme.DAY -> DAY_FILL
        ReaderTheme.SEPIA -> SEPIA_FILL
        ReaderTheme.NIGHT -> NIGHT_FILL
    }

    fun ink(theme: ReaderTheme) = when (theme) {
        ReaderTheme.DAY -> DAY_INK
        ReaderTheme.SEPIA -> SEPIA_INK
        ReaderTheme.NIGHT -> NIGHT_INK
    }
}

/**
 * B43 VP03: frame v9-b09's translation bar: one 56 row on the surface under the focus bar, the accent translate icon,
 * the offer in 14/500, Translate as a rounded accent button and the options behind a vertical ellipsis, a hairline below.
 * The same views (their names, states and clicks) are rearranged; [apply] with false puts the platform bar back.
 */
internal class V12TranslateLook(
    private val context: Context,
    private val bar: LinearLayout,
    private val row: LinearLayout,
    private val message: TextView,
    private val button: Button,
    private val options: ImageButton,
) {
    private val barPadding = padding(bar)
    private val barBackground: Drawable? = bar.background
    private val rowPadding = padding(row)
    private val messageLook = TextLook(message)
    private val buttonLook = TextLook(button)
    private val buttonBackground: Drawable? = button.background
    private val buttonAnimator = button.stateListAnimator
    private val buttonElevation = button.elevation
    private val buttonGravity = button.gravity
    private val optionsDrawable: Drawable? = options.drawable
    private val optionsBackground: Drawable? = options.background
    private val optionsScale = options.scaleType
    private val icon = ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.CENTER
    }
    private val hairline = View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private var drawn: V12Palette? = null
    private var on = false

    private var line = false

    fun apply(v12: Boolean, useLine: Boolean = false) {
        val palette = if (v12) V12Tokens.palette(context) else null
        if (v12 == on && palette == drawn && line == useLine) return
        if (line) {
            icon.imageTintList = null
            icon.scaleType = ImageView.ScaleType.CENTER
            options.imageTintList = null
            options.setPadding(0, 0, 0, 0)
        }
        line = useLine
        on = v12
        drawn = palette
        listOf(message, button, options, icon, hairline, row).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        if (line) {
            bar.setPadding(0, 0, 0, 0)
            bar.setBackgroundColor(LineFill.tint.of(context))
            row.setPaddingRelative(context.lineDp(16), 0, context.lineDp(4), 0)
            row.minimumHeight = context.lineDp(56)
            val ink = ColorStateList.valueOf(LineWords.words.of(context))
            icon.setImageResource(Signs.drawable.line_icon_translate)
            icon.imageTintList = ink
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            row.addView(icon, LinearLayout.LayoutParams(context.lineDp(24), context.lineDp(24)).apply {
                marginEnd = context.lineDp(12)
            })
            val sample = context.lineWords("", LineTypes.smallButton)
            for (view in listOf(message, button)) {
                view.setTextColor(ink)
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sample.textSize)
                view.typeface = sample.typeface
            }
            button.background = context.lineShape(null, 24, LineEdge.outline)
            button.stateListAnimator = null
            button.elevation = 0f
            options.background = null
            options.setImageResource(Signs.drawable.line_icon_more)
            options.scaleType = ImageView.ScaleType.FIT_CENTER
            options.imageTintList = ink
            val inset = context.lineDp(12)
            options.setPadding(inset, inset, inset, inset)
            row.addView(message, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            row.addView(options, LinearLayout.LayoutParams(context.lineDp(48), context.lineDp(48)))
            bar.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        if (palette == null) {
            bar.setPadding(barPadding[0], barPadding[1], barPadding[2], barPadding[3])
            bar.background = barBackground
            row.setPadding(rowPadding[0], rowPadding[1], rowPadding[2], rowPadding[3])
            row.minimumHeight = 0
            messageLook.restore()
            buttonLook.restore()
            button.background = buttonBackground
            button.stateListAnimator = buttonAnimator
            button.elevation = buttonElevation
            button.gravity = buttonGravity
            options.setImageDrawable(optionsDrawable)
            options.background = optionsBackground
            options.scaleType = optionsScale
            bar.addView(message)
            row.addView(button, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(options, WRAP_CONTENT, WRAP_CONTENT)
            bar.addView(row)
            return
        }
        bar.setPadding(0, 0, 0, 0)
        bar.setBackgroundColor(palette.surface)
        row.setPaddingRelative(context.dp(14), 0, context.dp(4), 0)
        row.minimumHeight = context.dp(56)
        icon.setImageDrawable(V12IconDrawable(context, V12Icon.TRANSLATE, palette.accent, context.dp(20)))
        message.v12Text(palette.text, 14f, 500)
        button.v12SmallPill(palette, V12ButtonKind.PRIMARY)
        fun tile(color: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = context.dp(8).toFloat()
        }
        button.background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), tile(palette.sunken))
            addState(intArrayOf(), android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(palette.ripple), tile(palette.accent), null))
        }
        options.setImageDrawable(V12IconDrawable(context, V12Icon.MENU_V, palette.muted, context.dp(22)))
        options.background = v12SlotBackground(palette)
        options.scaleType = ImageView.ScaleType.CENTER
        row.addView(icon, LinearLayout.LayoutParams(context.dp(24), context.dp(24)).apply { marginEnd = context.dp(10) })
        row.addView(message, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, context.dp(48)).apply { marginStart = context.dp(10) })
        row.addView(options, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        bar.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        hairline.setBackgroundColor(palette.hairline)
        bar.addView(hairline, LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, context.dp(1))))
    }

    private fun padding(view: View) = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)

    /** The platform text look of a view, kept so the v12 look can be taken off again. */
    private class TextLook(private val view: TextView) {
        private val colors: ColorStateList = view.textColors
        private val size = view.textSize
        private val typeface: Typeface? = view.typeface
        private val padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        private val minHeight = view.minHeight
        private val minWidth = view.minWidth

        fun restore() {
            view.setTextColor(colors)
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            view.typeface = typeface
            view.setPadding(padding[0], padding[1], padding[2], padding[3])
            view.minHeight = minHeight
            view.minWidth = minWidth
        }
    }
}

/** A v12 pill drawn 36 high inside a 48 target (frame `.btn.sm`): 14/600, 14 at the sides; sunken when disabled. */
internal fun TextView.v12SmallPill(palette: V12Palette, kind: V12ButtonKind) {
    val colors = palette.button(kind)
    val inset = (48 - 36) / 2
    background = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled),
            v12PillBackground(context, palette, V12Fill(palette.sunken, palette.sunken, palette.tertiary), inset))
        addState(intArrayOf(), v12PillBackground(context, palette, colors, inset))
    }
    stateListAnimator = null
    elevation = 0f
    v12Text(colors.text, 14f, 600)
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(palette.tertiary, colors.text)))
    isAllCaps = false
    gravity = Gravity.CENTER
    minHeight = context.dp(48)
    minWidth = context.dp(48)
    setPaddingRelative(context.dp(14), 0, context.dp(14), 0)
}

/** A checkable choice as a v12 row: 48 high, 15/500, the accent check at its end while it is on (frame v9-b09). */
internal fun CompoundButton.v12CheckRow(palette: V12Palette) {
    buttonDrawable = null
    background = v12RowBackground(palette)
    v12Text(palette.text, V12Sheet.ROW_TITLE_SP, 500)
    minHeight = context.dp(V12Sheet.ROW)
    setPaddingRelative(context.dp(V12Sheet.INSET), 0, context.dp(V12Sheet.INSET), 0)
    val check = V12IconDrawable(context, V12Icon.CHECK, palette.accent, context.dp(20))
    val size = check.intrinsicWidth
    val states = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), check)
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        setBounds(0, 0, size, size)
    }
    setCompoundDrawablesRelative(null, null, states, null)
    compoundDrawablePadding = context.dp(12)
}

/** Frame v9-b09's note under the choices: where translation runs, after a hairline. */
internal fun v12TranslationNote(context: Context, palette: V12Palette): View = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    addView(View(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(palette.hairline)
    }, LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, context.dp(1))).apply { topMargin = context.dp(4) })
    addView(TextView(context).apply {
        setText(R.string.b43_translate_on_device)
        v12Text(palette.muted, 12f)
        val phone = V12IconDrawable(context, V12Icon.SMARTPHONE, palette.muted, context.dp(16))
        phone.setBounds(0, 0, phone.intrinsicWidth, phone.intrinsicHeight)
        setCompoundDrawablesRelative(phone, null, null, null)
        compoundDrawablePadding = context.dp(8)
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(context.dp(V12Sheet.INSET), context.dp(8), context.dp(V12Sheet.INSET), context.dp(10))
    })
}

/**
 * A v12 popover (frame `.pop`, 270 wide, and the reader's `.aapanel`, 316): the surface, radius 14, a hairline edge and
 * the menu shadow, opened under [anchor] with its end edge [endGap] inside the anchor's end. Touching outside closes it.
 */
internal fun v12Popover(activity: Activity, palette: V12Palette, content: View, anchor: View, width: Int = 270,
    endGap: Int = 6, topGap: Int = 0): PopupWindow {
    val shown = minOf(activity.dp(width), activity.resources.displayMetrics.widthPixels - activity.dp(20))
    // Gravity.END follows the anchor's direction, but the offset is in screen pixels.
    val towardStart = if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) 1 else -1
    return PopupWindow(content, shown, WRAP_CONTENT, true).apply {
        setBackgroundDrawable(GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = activity.dp(14).toFloat()
            setStroke(maxOf(1, activity.dp(1)), palette.hairline)
        })
        elevation = activity.dp(8).toFloat()
        isOutsideTouchable = true
        showAsDropDown(anchor, towardStart * activity.dp(endGap), activity.dp(topGap), Gravity.END)
    }
}

/**
 * The reader player's skip control (frame `.skip`): the turn icon over the seconds it moves, "−15" or "+15", in
 * 11/600, centred in its 48 slot.
 */
internal class V12SkipDrawable(context: Context, icon: V12Icon, private val label: String, color: Int) : Drawable() {
    private val glyph = V12IconDrawable(context, icon, color, context.dp(20))
    private val gap = context.dp(2)
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics)
        typeface = org.lemma.browser.shell.chrome.v12Typeface(600)
        textAlign = android.graphics.Paint.Align.CENTER
    }
    private val textHeight get() = paint.descent() - paint.ascent()

    override fun getIntrinsicWidth() = maxOf(glyph.intrinsicWidth, paint.measureText(label).toInt())
    override fun getIntrinsicHeight() = glyph.intrinsicHeight + gap + textHeight.toInt()

    override fun draw(canvas: android.graphics.Canvas) {
        val box = bounds
        val top = box.centerY() - intrinsicHeight / 2
        val left = box.centerX() - glyph.intrinsicWidth / 2
        glyph.setBounds(left, top, left + glyph.intrinsicWidth, top + glyph.intrinsicHeight)
        glyph.draw(canvas)
        canvas.drawText(label, box.exactCenterX(), top + glyph.intrinsicHeight + gap - paint.ascent(), paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        glyph.alpha = alpha
    }

    override fun setColorFilter(filter: android.graphics.ColorFilter?) {
        paint.colorFilter = filter
        glyph.colorFilter = filter
    }

    @Deprecated("Drawable.getOpacity is deprecated")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** A 44 round sunken stepper with a 22 icon (the frames' − and +); dimmed while it cannot step. */
internal fun v12Stepper(context: Context, palette: V12Palette, icon: V12Icon, label: Int): ImageButton =
    object : ImageButton(context) {
        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            alpha = if (enabled) 1f else 0.4f
        }
    }.apply {
        contentDescription = context.getString(label)
        setImageDrawable(V12IconDrawable(context, icon, palette.text, context.dp(22)))
        scaleType = ImageView.ScaleType.CENTER
        background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(palette.ripple),
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.sunken)
            }, null)
        minimumWidth = context.dp(V12Sheet.SLOT)
        minimumHeight = context.dp(V12Sheet.SLOT)
    }

/**
 * The frame's segmented control (`.seg`): the choices as radio buttons on a sunken pill, the current one on the
 * surface in the text ink. Each keeps a 48 target with a smaller visible selected pill.
 */
internal fun v12Segments(context: Context, palette: V12Palette, labels: List<String>, selected: Int,
    changed: (Int) -> Unit): RadioGroup = RadioGroup(context).apply {
    orientation = LinearLayout.HORIZONTAL
    background = InsetDrawable(GradientDrawable().apply {
        setColor(palette.sunken)
        cornerRadius = context.dp(20).toFloat()
    }, 0, context.dp(2), 0, context.dp(2))
    setPadding(context.dp(3), 0, context.dp(3), 0)
    labels.forEachIndexed { index, label ->
        addView(RadioButton(context).apply {
            id = View.generateViewId()
            text = label
            buttonDrawable = null
            gravity = Gravity.CENTER
            v12Text(palette.muted, 14f, 600)
            setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.text, palette.muted)))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), InsetDrawable(GradientDrawable().apply {
                    setColor(palette.surface)
                    cornerRadius = context.dp(17).toFloat()
                }, 0, context.dp(5), 0, context.dp(5)))
                addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
            }
            minHeight = context.dp(48)
            minimumHeight = context.dp(48)
            minWidth = context.dp(48)
            minimumWidth = context.dp(48)
            setPaddingRelative(context.dp(8), 0, context.dp(8), 0)
            isChecked = index == selected
        }, RadioGroup.LayoutParams(WRAP_CONTENT, context.dp(48)))
    }
    setOnCheckedChangeListener { group, id -> group.indexOfChild(group.findViewById(id)).takeIf { it >= 0 }?.let(changed) }
}

/**
 * The reader theme tiles (frame `.sw`): Day, Sepia and Night in their own colours, 44 high with 8 between, the
 * current one ringed in accent.
 */
internal fun v12ThemeTiles(context: Context, palette: V12Palette, selected: ReaderTheme, changed: (ReaderTheme) -> Unit):
    RadioGroup = RadioGroup(context).apply {
    orientation = LinearLayout.HORIZONTAL
    V12ReaderTiles.order.forEachIndexed { index, theme ->
        fun tile(stroke: Int, width: Int) = GradientDrawable().apply {
            setColor(V12ReaderTiles.fill(theme))
            cornerRadius = context.dp(10).toFloat()
            setStroke(width, stroke)
        }
        addView(RadioButton(context).apply {
            id = View.generateViewId()
            setText(theme.label)
            buttonDrawable = null
            gravity = Gravity.CENTER
            v12Text(V12ReaderTiles.ink(theme), 13f, 600)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), tile(palette.accent, context.dp(2)))
                addState(intArrayOf(), tile(palette.border, maxOf(1, context.dp(1))))
            }
            minHeight = context.dp(48)
            minimumHeight = context.dp(48)
            isChecked = theme == selected
            setOnCheckedChangeListener { _, checked -> if (checked) changed(theme) }
        }, RadioGroup.LayoutParams(0, context.dp(48), 1f).apply {
            if (index < V12ReaderTiles.order.lastIndex) marginEnd = context.dp(8)
        })
    }
}

/** A labelled line of the reader's text panel: the label at the start, its control at the end (frame `.aapanel .r`). */
internal fun v12PanelLine(context: Context, palette: V12Palette, label: Int, control: View): View =
    LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(44)
        addView(TextView(context).apply {
            setText(label)
            v12Text(palette.muted, 14f, 500)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(control)
    }
