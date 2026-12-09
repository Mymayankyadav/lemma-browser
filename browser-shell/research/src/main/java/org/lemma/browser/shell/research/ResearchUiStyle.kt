// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import kotlin.math.roundToInt

internal class ResearchUiStyle(private val context: Context) {
    enum class Action { REGULAR, PRIMARY, STOP }

    val surface = context.getColor(R.color.research_surface)
    val field = context.getColor(R.color.research_field)
    val border = context.getColor(R.color.research_border)
    val ink = context.getColor(R.color.research_ink)
    val muted = context.getColor(R.color.research_secondary)
    val action = context.getColor(R.color.research_action)
    val ai = context.getColor(R.color.research_ai)
    val aiSoft = context.getColor(R.color.research_ai_soft)
    val warning = context.getColor(R.color.research_warning)
    val warningSoft = context.getColor(R.color.research_warning_soft)

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    fun rounded(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT, topOnly: Boolean = false) =
        GradientDrawable().apply {
            setColor(fill)
            val corner = dp(radius).toFloat()
            if (topOnly) cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
            else cornerRadius = corner
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun pair(first: View, second: View) = LinearLayout(context).apply {
        isBaselineAligned = false
        gravity = Gravity.CENTER_VERTICAL
        addView(first, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(second, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
    }

    fun line(size: Float, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    fun heading(label: Int) = line(14f, muted, bold = true).apply {
        setText(label)
        setPaddingRelative(0, dp(13), 0, dp(5))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }

    fun button(label: Int, tone: Action = Action.REGULAR, click: () -> Unit) = Button(context).apply {
        val fill = when (tone) {
            Action.REGULAR -> surface
            Action.PRIMARY -> action
            Action.STOP -> context.getColor(R.color.research_danger)
        }
        val text = when (tone) {
            Action.REGULAR -> ink
            Action.PRIMARY -> context.getColor(R.color.research_on_action)
            Action.STOP -> context.getColor(R.color.research_on_danger)
        }
        val stroke = if (tone == Action.REGULAR) border else Color.TRANSPARENT
        background = RippleDrawable(ColorStateList.valueOf(0x24000000), rounded(fill, 22, stroke), null)
        backgroundTintList = null
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(muted, text)))
        setText(label)
        isAllCaps = false
        textSize = 14f
        minWidth = dp(48)
        minimumWidth = dp(48)
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPaddingRelative(dp(10), dp(8), dp(10), dp(8))
        setOnClickListener { click() }
    }

    fun editor(hint: Int, multiline: Boolean = false, limit: Int? = null) = EditText(context).apply {
        setHint(hint)
        textSize = 16f
        setTextColor(ink)
        setHintTextColor(muted)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(field, 12, action))
            addState(intArrayOf(), rounded(field, 12, border))
        }
        backgroundTintList = null
        inputType = InputType.TYPE_CLASS_TEXT or if (multiline) {
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        } else InputType.TYPE_TEXT_VARIATION_URI
        if (multiline) gravity = Gravity.TOP or Gravity.START else setSingleLine(true)
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            if (multiline) EditorInfo.IME_ACTION_NONE else EditorInfo.IME_ACTION_DONE
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        minHeight = dp(48)
        setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
        if (limit != null) filters = arrayOf(characterLimit(limit))
    }

    fun stacked(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun characterLimit(limit: Int) = InputFilter { source, start, end, dest, dstart, dend ->
        val available = limit - Character.codePointCount(dest, 0, dstart) - Character.codePointCount(dest, dend, dest.length)
        when {
            Character.codePointCount(source, start, end) <= available -> null
            available <= 0 -> ""
            else -> source.subSequence(start, Character.offsetByCodePoints(source, start, available))
        }
    }
}
