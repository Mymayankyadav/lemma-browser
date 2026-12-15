// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import kotlin.math.roundToInt

internal class TabSwitcherStyle(
    private val context: Context,
    private val privateMode: Boolean,
) {
    private val night: Boolean
        get() = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES

    /** B43 VP04: frame v9-b03-tab-switcher's tokens while v12 is on (read when the switcher is made). */
    private val v12 = BrowserChromePreferences(context).v12Look
    val isV12: Boolean get() = v12
    private val v12Palette: V12Palette?
        get() = if (!v12) null else if (privateMode) V12Tokens.privatePalette(context) else V12Tokens.palette(context)

    val page: Int get() = v12Palette?.page ?: when {
        privateMode -> colour(0xfff3f0f8, 0xff24212c)
        else -> colour(0xfff5f3ef, 0xff262624)
    }
    val card: Int get() = v12Palette?.surface ?: colour(0xffffffff, 0xff343432)
    val border: Int get() = v12Palette?.border ?: colour(0xffd4d1c9, 0xff50504d)
    val ink: Int get() = v12Palette?.text ?: colour(0xff181716, 0xfff9f9f5)
    val secondary: Int get() = v12Palette?.muted ?: colour(0xff5e5d59, 0xffcac9c1)
    val purple: Int get() = if (v12 && privateMode) V12Tokens.privatePalette(context).accent else colour(0xff6b4fa0, 0xffc6aef2)
    val purpleSoft: Int get() = colour(0xffefe9f8, 0xff3a3348)
    val accent: Int get() = v12Palette?.accent ?: if (privateMode) purple else colour(0xffa8476d, 0xffe993b2)
    val accentSoft: Int get() = v12Palette?.accentSoft ?: if (privateMode) purpleSoft else colour(0xfff4e5ea, 0xff59424b)
    val sunk: Int get() = v12Palette?.sunken ?: colour(0xffece9e2, 0xff2e2e2c)
    val danger: Int get() = v12Palette?.danger?.takeIf { it != 0 } ?: colour(0xffb83a2e, 0xfff28570)
    val snack: Int get() = colour(0xff2b2a28, 0xfff2efe7)
    val snackInk: Int get() = colour(0xfff5f3ef, 0xff1d1d1b)

    private fun colour(day: Long, dark: Long): Int = if (night) dark.toInt() else day.toInt()

    fun groupColour(value: TabGroupColour): Int = when (value) {
        TabGroupColour.PINK -> colour(0xffa8476d, 0xffe993b2)
        TabGroupColour.ORANGE -> colour(0xffa64b23, 0xfff6a782)
        TabGroupColour.YELLOW -> colour(0xff8b6500, 0xfff0c55a)
        TabGroupColour.GREEN -> colour(0xff2f7d4f, 0xff7fc79a)
        TabGroupColour.TEAL -> colour(0xff287b78, 0xff80cbc4)
        TabGroupColour.BLUE -> colour(0xff2f6db5, 0xff8db8ea)
        TabGroupColour.PURPLE -> purple
        TabGroupColour.GREY -> secondary
    }

    fun groupLabel(value: TabGroupColour): Int = when (value) {
        TabGroupColour.PINK -> R.string.switcher_pink
        TabGroupColour.ORANGE -> R.string.switcher_orange
        TabGroupColour.YELLOW -> R.string.switcher_yellow
        TabGroupColour.GREEN -> R.string.switcher_green
        TabGroupColour.TEAL -> R.string.switcher_teal
        TabGroupColour.BLUE -> R.string.switcher_blue
        TabGroupColour.PURPLE -> R.string.switcher_purple
        TabGroupColour.GREY -> R.string.switcher_grey
    }

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    fun surface(color: Int, radius: Int = 14, line: Int? = null, lineWidth: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(color)
            if (line != null) setStroke(dp(lineWidth), line)
        }

    fun ripple(background: Drawable? = null, radius: Int = 12): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf((accent and 0xffffff) or 0x28000000),
            background, surface(0xffffffff.toInt(), radius),
        )

    fun text(value: CharSequence, size: Float = 14f, color: Int = ink): TextView = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    fun button(label: Int, color: Int = ink, action: () -> Unit): Button = Button(context).apply {
        setText(label)
        textSize = 14f
        isAllCaps = false
        setTextColor(color)
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        minHeight = dp(48)
        minimumWidth = dp(48)
        minWidth = dp(48)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = ripple()
        if (v12) stateListAnimator = null
        setOnClickListener { action() }
    }

    fun iconButton(icon: TabSwitcherIcon, label: CharSequence, color: Int = ink, action: (View) -> Unit): ImageButton =
        ImageButton(context).apply {
            minimumHeight = dp(48)
            minimumWidth = dp(48)
            background = ripple()
            setImageDrawable(drawIcon(icon, color, 22))
            contentDescription = label
            setOnClickListener(action)
        }

    fun drawIcon(icon: TabSwitcherIcon, color: Int = ink, size: Int = 22): Drawable =
        SwitcherIconDrawable(icon, color, dp(size))

    fun View.switcherState(value: CharSequence) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            stateDescription = value
        } else if (value.isNotEmpty()) {
            contentDescription = listOfNotNull(contentDescription, value).joinToString(", ")
        }
    }
}

internal enum class TabSwitcherIcon { SEARCH, ADD, MENU, CLOSE, BACK, EXPAND, COLLAPSE, CHECK, PIN, WINDOW, DOCUMENT, CLOCK, GLOBE, EYE_OFF }

private class SwitcherIconDrawable(
    private val icon: TabSwitcherIcon,
    color: Int,
    private val size: Int,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = canvas.drawLine(x1, y1, x2, y2, paint)
        fun path(points: Path.() -> Unit) = canvas.drawPath(Path().apply(points), paint)
        when (icon) {
            TabSwitcherIcon.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 5.5f, paint)
                line(15f, 15f, 20f, 20f)
            }
            TabSwitcherIcon.ADD -> {
                line(12f, 5f, 12f, 19f)
                line(5f, 12f, 19f, 12f)
            }
            TabSwitcherIcon.MENU -> {
                paint.style = Paint.Style.FILL
                for (y in 5..19 step 7) canvas.drawCircle(12f, y.toFloat(), 1.65f, paint)
                paint.style = Paint.Style.STROKE
            }
            TabSwitcherIcon.CLOSE -> {
                line(6f, 6f, 18f, 18f)
                line(6f, 18f, 18f, 6f)
            }
            TabSwitcherIcon.BACK -> {
                line(5f, 12f, 19f, 12f)
                path { moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f) }
            }
            TabSwitcherIcon.EXPAND -> path { moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f) }
            TabSwitcherIcon.COLLAPSE -> path { moveTo(6f, 15f); lineTo(12f, 9f); lineTo(18f, 15f) }
            TabSwitcherIcon.CHECK -> path { moveTo(4f, 12f); lineTo(9f, 17f); lineTo(20f, 6f) }
            TabSwitcherIcon.PIN -> {
                path { moveTo(7f, 4f); lineTo(17f, 4f); lineTo(15f, 7f); lineTo(15f, 11f); lineTo(18f, 15f)
                    lineTo(6f, 15f); lineTo(9f, 11f); lineTo(9f, 7f); close() }
                line(12f, 15f, 12f, 21f)
            }
            TabSwitcherIcon.WINDOW -> {
                canvas.drawRoundRect(3f, 5f, 21f, 19f, 2f, 2f, paint)
                canvas.drawRect(12f, 11f, 18f, 16f, paint)
            }
            TabSwitcherIcon.DOCUMENT -> {
                canvas.drawRoundRect(5f, 3f, 19f, 21f, 2f, 2f, paint)
                line(8f, 9f, 16f, 9f)
                line(8f, 13f, 16f, 13f)
                line(8f, 17f, 13f, 17f)
            }
            TabSwitcherIcon.CLOCK -> {
                canvas.drawCircle(12f, 12f, 8.5f, paint)
                line(12f, 7f, 12f, 12f)
                line(12f, 12f, 16f, 14f)
            }
            TabSwitcherIcon.GLOBE -> {
                canvas.drawCircle(12f, 12f, 8.5f, paint)
                line(3.5f, 12f, 20.5f, 12f)
                canvas.drawOval(8f, 3.5f, 16f, 20.5f, paint)
            }
            TabSwitcherIcon.EYE_OFF -> {
                path { moveTo(3f, 12f); cubicTo(6f, 6.5f, 18f, 6.5f, 21f, 12f); cubicTo(18f, 17.5f, 6f, 17.5f, 3f, 12f) }
                canvas.drawCircle(12f, 12f, 2.6f, paint)
                line(4f, 4f, 20f, 20f)
            }
        }
        canvas.restore()
    }
}
