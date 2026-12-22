// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * B43 · the v12 sheet primitives (assets-v12 spec section 9 and the frames' kit sheets): a phone sheet is a bottom
 * sheet over the scrim with a 56 head (grabber, 18/600 title, Close in a 44 slot) and top corners 24; tablet and
 * desktop show the same content as a dialog without the grabber. The other kit sheets reuse these pieces.
 */
internal object V12Sheet {
    const val HEAD = 56
    const val GRABBER_WIDTH = 36
    const val GRABBER_HEIGHT = 4
    const val GRABBER_TOP = 6
    const val CORNER = 24
    const val SLOT = 44
    const val TITLE_SP = 18f
    const val HEADING_SP = 12f
    const val HEADING_TRACKING = 0.08f
    const val ROW = 48
    const val LIST_ROW = 56
    const val ROW_ICON = 22
    const val ROW_ICON_GAP = 14
    const val ROW_TITLE_SP = 15f
    const val ROW_DETAIL_SP = 13f
    const val INSET = 16
    const val CHIP = 32
    const val CHIP_ICON = 16
    const val CHIP_SP = 13f
    const val BUTTON = 48
    const val BUTTON_SP = 15f
    const val FIELD = 48
    const val DIALOG_WIDTH = 560
    const val DIALOG_MARGIN = 24
    /** Tablet and desktop dialogs of the frames (.br-overlay-panel): 440 wide (menus 388), 16 from the bottom, corners 16. */
    const val PANEL_WIDTH = 440
    const val MENU_WIDTH = 388
    const val PANEL_MARGIN = 16
    const val DIALOG_CORNER = 16
    const val WIDE_DP = 700
    const val ELEVATION = 16

    /** The v12 scrim: rgb(20 20 19 / .36) by day, rgb(0 0 0 / .52) at night. */
    const val DAY_SCRIM = 0x5C141413
    const val NIGHT_SCRIM = 0x85000000.toInt()

    /** Tablet and desktop: the browser's own wide breakpoint (B29). */
    fun wide(screenWidthDp: Int): Boolean = screenWidthDp > WIDE_DP

    fun wide(context: Context): Boolean = wide(context.resources.configuration.screenWidthDp)

    fun night(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun scrim(night: Boolean): Int = if (night) NIGHT_SCRIM else DAY_SCRIM

    /** A dialog's window dim stands in for the scrim: black at the scrim's opacity. */
    fun dim(night: Boolean): Float = (scrim(night) ushr 24) / 255f

    /** Corner radii (top-left, top-right, bottom-right, bottom-left) of the sheet body, in dp. */
    fun corners(wide: Boolean, anchoredTop: Boolean = false): List<Int> = when {
        wide -> List(4) { DIALOG_CORNER }
        anchoredTop -> listOf(0, 0, CORNER, CORNER)
        else -> listOf(CORNER, CORNER, 0, 0)
    }
}

/** Fill, outline and ink of a chip or a button. */
internal data class V12Fill(val fill: Int, val stroke: Int, val text: Int)

internal enum class V12ButtonKind { PRIMARY, OUTLINED, QUIET }

/** A chip: outlined (border token) or current (accent-soft with accent-ink text). */
internal fun V12Palette.chip(on: Boolean): V12Fill = if (on) V12Fill(accentSoft, accentSoft, accentInk) else V12Fill(surface, border, text)

internal fun V12Palette.button(kind: V12ButtonKind): V12Fill = when (kind) {
    V12ButtonKind.PRIMARY -> V12Fill(accent, accent, onAccent)
    V12ButtonKind.OUTLINED -> V12Fill(surface, border, text)
    V12ButtonKind.QUIET -> V12Fill(Color.TRANSPARENT, Color.TRANSPARENT, accentInk)
}

/** The pressed-state ink of every v12 control: the text colour at 12 %. */
internal val V12Palette.ripple: Int get() = (text and 0x00FFFFFF) or 0x1F000000

internal fun Context.v12Px(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

private fun Context.v12PxF(value: Int): Float = value * resources.displayMetrics.density

/** Text weights the frames use (400, 500, 600); API 26 and 27 fall back to the medium and bold families. */
internal fun v12Typeface(weight: Int): Typeface = when {
    Build.VERSION.SDK_INT >= 28 -> Typeface.create(Typeface.DEFAULT, weight, false)
    weight >= 600 -> Typeface.DEFAULT_BOLD
    weight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
    else -> Typeface.DEFAULT
}

internal fun TextView.v12Text(color: Int, sp: Float, weight: Int = 400) {
    setTextColor(color)
    textSize = sp
    typeface = v12Typeface(weight)
}

/** A pill (radius half the height) with an optional 1 dp outline, drawn [verticalInset] dp inside a taller target. */
internal fun v12PillBackground(context: Context, palette: V12Palette, colors: V12Fill, verticalInset: Int = 0): Drawable {
    fun pill(fill: Int, stroke: Int?) = GradientDrawable().apply {
        cornerRadius = context.v12PxF(999)
        setColor(fill)
        if (stroke != null && stroke != fill) setStroke(context.v12Px(1), stroke)
    }
    val inset = context.v12Px(verticalInset)
    return RippleDrawable(
        ColorStateList.valueOf(palette.ripple),
        InsetDrawable(pill(colors.fill, colors.stroke), 0, inset, 0, inset),
        InsetDrawable(pill(Color.WHITE, null), 0, inset, 0, inset),
    )
}

/** Row and icon-slot press ink, bounded to the view (or borderless for a 44 icon slot). */
internal fun v12RowBackground(palette: V12Palette): Drawable =
    RippleDrawable(ColorStateList.valueOf(palette.ripple), null, ColorDrawable(Color.WHITE))

internal fun v12SlotBackground(palette: V12Palette): Drawable = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, null)

/** The sheet body: surface, top corners 24 on a phone (all four on a dialog), the sheet shadow. */
internal fun v12SheetBackground(context: Context, palette: V12Palette, wide: Boolean, anchoredTop: Boolean = false): GradientDrawable =
    GradientDrawable().apply {
        setColor(palette.surface)
        cornerRadii = V12Sheet.corners(wide, anchoredTop).flatMap { radius -> List(2) { context.v12PxF(radius) } }.toFloatArray()
    }

internal fun View.v12SheetBody(palette: V12Palette, wide: Boolean, anchoredTop: Boolean = false) {
    background = v12SheetBackground(context, palette, wide, anchoredTop)
    elevation = context.v12PxF(V12Sheet.ELEVATION)
    clipToOutline = true
}

/**
 * A dialog shown as a v12 sheet: transparent window, scrim dim; a bottom sheet on a phone, and on tablet and desktop
 * the frames' dialog, centred above the bottom edge with a 16 margin.
 */
internal fun Dialog.v12SheetWindow(context: Context, wide: Boolean, secure: Boolean) {
    window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(if (wide) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.BOTTOM)
        if (wide) attributes = attributes.apply { y = context.v12Px(V12Sheet.PANEL_MARGIN) }
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(V12Sheet.dim(V12Sheet.night(context)))
        if (secure) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/** The width of a v12 sheet window: the full width on a phone; [panel] dp (inside the 16 margins) as a dialog. */
internal fun v12SheetWidth(context: Context, wide: Boolean, panel: Int = V12Sheet.PANEL_WIDTH): Int =
    if (!wide) MATCH_PARENT
    else minOf(context.v12Px(panel), context.resources.displayMetrics.widthPixels - 2 * context.v12Px(V12Sheet.PANEL_MARGIN))

/** After show(): full width on a phone, at most [panel] wide as a dialog; the height wraps unless given. */
internal fun Dialog.v12SheetSize(context: Context, wide: Boolean, panel: Int = V12Sheet.PANEL_WIDTH, height: Int = WRAP_CONTENT) {
    window?.setLayout(v12SheetWidth(context, wide, panel), height)
}

/**
 * B43: a v12 sheet dialog around [content]: the head (title, Close in a 44 slot, the grabber on a phone) over a scroll
 * that stops at two thirds of the screen; a bottom sheet on a phone and the frames' dialog when wide. The caller shows it.
 */
internal fun v12SheetDialog(
    activity: Activity,
    palette: V12Palette,
    title: CharSequence,
    closeLabel: CharSequence,
    content: View,
    secure: Boolean,
    panel: Int = V12Sheet.PANEL_WIDTH,
    centerWide: Boolean = false,
    closeTarget: Int = V12Sheet.SLOT,
    /** Restyles the title for a sheet whose content is set in the Drive faces; its words stay [title]. */
    titleLook: TextView.() -> Unit = {},
): Dialog {
    val wide = V12Sheet.wide(activity)
    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val maximum = activity.resources.displayMetrics.heightPixels * 2 / 3
    dialog.setContentView(LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        v12SheetBody(palette, wide)
        addView(V12SheetHead(activity, palette, title, closeLabel, grabber = !wide, onClose = dialog::dismiss,
            closeTarget = closeTarget).apply { titleView.titleLook() })
        addView(object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maximum
                    else minOf(maximum, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply { addView(content) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    })
    dialog.setCanceledOnTouchOutside(true)
    dialog.v12SheetWindow(activity, wide, secure)
    if (wide && centerWide) dialog.window?.apply {
        setGravity(Gravity.CENTER)
        attributes = attributes.apply { y = 0 }
    }
    dialog.setOnShowListener { dialog.v12SheetSize(activity, wide, panel) }
    return dialog
}

/** A 44 x 44 icon slot with a 22 icon from the v12 set. */
internal fun v12IconButton(
    context: Context,
    palette: V12Palette,
    icon: V12Icon,
    label: CharSequence,
    color: Int = palette.text,
    size: Int = V12Size.ICON,
    action: (View) -> Unit,
): ImageButton = ImageButton(context).apply {
    setImageDrawable(V12IconDrawable(context, icon, color, context.v12Px(size)))
    scaleType = ImageView.ScaleType.CENTER
    background = v12SlotBackground(palette)
    contentDescription = label
    minimumWidth = context.v12Px(V12Sheet.SLOT)
    minimumHeight = context.v12Px(V12Sheet.SLOT)
    setPadding(0, 0, 0, 0)
    setOnClickListener(action)
}

/** The sheet head: grabber (phone only), the title 18/600 on the left, Close on the right, a hairline under it. */
internal class V12SheetHead(
    context: Context,
    palette: V12Palette,
    title: CharSequence,
    closeLabel: CharSequence,
    grabber: Boolean,
    onClose: () -> Unit,
    /** A sheet that already has a Close control (with its id and TalkBack name) passes it here to keep it. */
    closeView: View? = null,
    closeTarget: Int = V12Sheet.SLOT,
) : LinearLayout(context) {
    val titleView: TextView
    val close: View
    val grabberView: View?
    private val actions = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        orientation = VERTICAL
        val frame = FrameLayout(context)
        grabberView = if (!grabber) null else View(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                cornerRadius = context.v12PxF(V12Sheet.GRABBER_HEIGHT / 2)
                setColor(palette.border)
            }
        }.also {
            frame.addView(it, FrameLayout.LayoutParams(context.v12Px(V12Sheet.GRABBER_WIDTH), context.v12Px(V12Sheet.GRABBER_HEIGHT),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = context.v12Px(V12Sheet.GRABBER_TOP) })
        }
        titleView = TextView(context).apply {
            text = title
            v12Text(palette.text, V12Sheet.TITLE_SP, 600)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        close = closeView ?: v12IconButton(context, palette, V12Icon.CLOSE, closeLabel) { onClose() }
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(context.v12Px(V12Sheet.INSET), if (grabber) context.v12Px(6) else 0, context.v12Px(8), 0)
            addView(titleView, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(actions)
            addView(close, LayoutParams(context.v12Px(closeTarget), context.v12Px(closeTarget)))
        }
        frame.addView(row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(frame, LayoutParams(MATCH_PARENT, context.v12Px(V12Sheet.HEAD)))
        addView(v12Hairline(context, palette))
    }

    /** A head action beside Close (for example Expand), in a 44 slot. */
    fun addAction(view: View) {
        actions.addView(view, LayoutParams(WRAP_CONTENT, context.v12Px(V12Sheet.SLOT)))
    }
}

internal fun v12Hairline(context: Context, palette: V12Palette): View = View(context).apply {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    setBackgroundColor(palette.hairline)
    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, context.v12Px(1)))
}

/** A group heading: 12/600 capitals in the muted ink, 14 above and 6 below at the 16 inset. */
internal fun v12GroupHeading(context: Context, palette: V12Palette, label: CharSequence): TextView = TextView(context).apply {
    text = label
    v12Text(palette.muted, V12Sheet.HEADING_SP, 600)
    isAllCaps = true
    letterSpacing = V12Sheet.HEADING_TRACKING
    setPaddingRelative(context.v12Px(V12Sheet.INSET), context.v12Px(14), context.v12Px(V12Sheet.INSET), context.v12Px(6))
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}

/** A list row: 22 icon, 14 gap, title in the text ink with an optional muted second line, and a trailing slot. */
internal open class V12Row(
    context: Context,
    palette: V12Palette,
    icon: V12Icon?,
    title: CharSequence,
    detail: CharSequence? = null,
    height: Int = V12Sheet.ROW,
    iconColor: Int = palette.text,
    titleColor: Int = palette.text,
) : LinearLayout(context) {
    val iconView: ImageView?
    val titleView: TextView
    val detailView: TextView?
    private val texts = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.v12Px(height)
        setPaddingRelative(context.v12Px(V12Sheet.INSET), context.v12Px(4), context.v12Px(V12Sheet.INSET), context.v12Px(4))
        background = v12RowBackground(palette)
        iconView = icon?.let {
            ImageView(context).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.CENTER
                setImageDrawable(V12IconDrawable(context, it, iconColor, context.v12Px(V12Sheet.ROW_ICON)))
            }
        }
        iconView?.let {
            addView(it, LayoutParams(context.v12Px(V12Sheet.ROW_ICON), context.v12Px(V12Sheet.ROW_ICON)).apply {
                marginEnd = context.v12Px(V12Sheet.ROW_ICON_GAP)
            })
        }
        titleView = TextView(context).apply {
            text = title
            v12Text(titleColor, V12Sheet.ROW_TITLE_SP, 400)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(titleView)
        detailView = detail?.let {
            TextView(context).apply {
                text = it
                v12Text(palette.muted, V12Sheet.ROW_DETAIL_SP, 400)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
        }
        detailView?.let(texts::addView)
        addView(texts, LayoutParams(0, WRAP_CONTENT, 1f))
    }

    /** A trailing value, chip, switch or icon slot, kept at the end of the row. */
    fun addTrailing(view: View) {
        addView(view, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.v12Px(8) })
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
}

/** A v12 chip (32 high inside a 44 target): outlined, or current in accent-soft; an optional 16 icon. */
internal fun TextView.v12Chip(palette: V12Palette, on: Boolean, icon: V12Icon? = null) {
    val colors = palette.chip(on)
    background = v12PillBackground(context, palette, colors, verticalInset = (V12Sheet.SLOT - V12Sheet.CHIP) / 2)
    stateListAnimator = null
    elevation = 0f
    v12Text(colors.text, V12Sheet.CHIP_SP, if (on) 600 else 500)
    isAllCaps = false
    gravity = Gravity.CENTER
    minHeight = context.v12Px(V12Sheet.SLOT)
    minimumHeight = context.v12Px(V12Sheet.SLOT)
    minWidth = context.v12Px(V12Sheet.SLOT)
    minimumWidth = context.v12Px(V12Sheet.SLOT)
    setPaddingRelative(context.v12Px(if (icon == null) 14 else 12), 0, context.v12Px(14), 0)
    compoundDrawablePadding = context.v12Px(6)
    val glyph = icon?.let { V12IconDrawable(context, it, colors.text, context.v12Px(V12Sheet.CHIP_ICON)) }
    glyph?.setBounds(0, 0, glyph.intrinsicWidth, glyph.intrinsicHeight)
    setCompoundDrawablesRelative(glyph, null, null, null)
}

/**
 * A v12 button, 48 high: primary (accent, on-accent ink), outlined (border token) or quiet (accent ink). A disabled
 * button is the sunken pill (quiet: no fill) with the tertiary ink.
 */
internal fun TextView.v12Button(palette: V12Palette, kind: V12ButtonKind) {
    val colors = palette.button(kind)
    val disabled = if (kind == V12ButtonKind.QUIET) colors.copy(text = palette.tertiary)
        else V12Fill(palette.sunken, palette.sunken, palette.tertiary)
    background = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), v12PillBackground(context, palette, disabled))
        addState(intArrayOf(), v12PillBackground(context, palette, colors))
    }
    stateListAnimator = null
    elevation = 0f
    v12Text(colors.text, V12Sheet.BUTTON_SP, 600)
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(palette.tertiary, colors.text)))
    isAllCaps = false
    gravity = Gravity.CENTER
    minHeight = context.v12Px(V12Sheet.BUTTON)
    minimumHeight = context.v12Px(V12Sheet.BUTTON)
    minWidth = context.v12Px(V12Sheet.BUTTON)
    minimumWidth = context.v12Px(V12Sheet.BUTTON)
    setPaddingRelative(context.v12Px(20), 0, context.v12Px(20), 0)
}

/** A frame button with a rectangular 8dp corner (rather than a chip's pill). Opt-in for the G surfaces. */
internal fun TextView.v12RoundedButton(palette: V12Palette, kind: V12ButtonKind, radius: Int = 8,
    destructive: Boolean = false) {
    v12Button(palette, kind)
    val colors = if (destructive) V12Fill(palette.danger, palette.danger, palette.onAccent) else palette.button(kind)
    val disabled = if (kind == V12ButtonKind.QUIET) colors.copy(text = palette.tertiary)
        else V12Fill(palette.sunken, palette.sunken, palette.tertiary)
    fun shape(fill: Int, stroke: Int) = GradientDrawable().apply {
        cornerRadius = context.v12PxF(radius)
        setColor(fill)
        if (stroke != fill) setStroke(context.v12Px(1), stroke)
    }
    fun state(fill: V12Fill) = RippleDrawable(ColorStateList.valueOf(palette.ripple),
        shape(fill.fill, fill.stroke), shape(Color.WHITE, Color.WHITE))
    background = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), state(disabled))
        addState(intArrayOf(), state(colors))
    }
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(palette.tertiary, colors.text)))
}

/** The v12 switch: accent track when on, border track when off. */
internal fun Switch.v12Switch(palette: V12Palette) {
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    // B46: an opaque pill track (the platform track is drawn at 30% alpha, which washed the on colour out).
    fun pill(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = context.v12Px(40).toFloat()
        setSize(context.v12Px(44), context.v12Px(24))
    }
    trackTintList = null
    trackDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), pill(palette.accent))
        addState(intArrayOf(), pill(palette.border))
    }
    thumbTintList = ColorStateList(states, intArrayOf(palette.onAccent, palette.surface))
    setTextColor(palette.text)
}
