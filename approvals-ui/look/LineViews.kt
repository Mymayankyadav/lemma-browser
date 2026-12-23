// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.text.LineBreaker
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R
import kotlin.math.roundToInt

fun Context.lineDp(n: Number) = (resources.displayMetrics.density * n.toFloat()).roundToInt()
val Context.lineNight get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
val Context.lineLarge get() = resources.configuration.fontScale >= 1.5f

private var fonts: LineFonts? = null
internal fun Context.fonts() = fonts ?: LineFonts(
    applicationContext, R.font.line_anek_latin, R.font.line_stix_two, R.font.line_stix_two_italic,
).also { fonts = it }

fun Assistant.displayName(context: Context, inSentence: Boolean = false) = context.getString(when (this) {
    Assistant.CLAUDE -> R.string.line_named_claude
    Assistant.CHATGPT -> R.string.line_named_chatgpt
    Assistant.OTHER -> if (inSentence) R.string.line_your_assistant else R.string.line_unnamed
})

fun <V : View> V.lineBox(name: CharSequence) = apply { setTag(R.id.line_box, name.toString()) }

fun Context.lineWords(
    words: CharSequence,
    type: LineType = LineTypes.row,
    tint: LineColour = LineWords.words,
    balanced: Boolean = false,
) = TextView(this).apply {
    lineText(words, type, tint.of(context), context.fonts())
    setTag(R.id.line_type, type)
    hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    if (balanced) breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
    lineBox(words)
}

fun Context.lineShape(fill: LineColour?, radius: Int, edge: LineColour? = null, stroke: Int = 2) =
    GradientDrawable().apply {
        setColor(fill?.of(this@lineShape) ?: Color.TRANSPARENT)
        cornerRadius = lineDp(radius).toFloat()
        if (edge != null) setStroke(lineDp(stroke), edge.of(this@lineShape))
    }

internal fun View.tap(tint: LineColour, onTap: () -> Unit) {
    val colour = tint.of(context) and 0xffffff or (31 shl 24)
    foreground = RippleDrawable(ColorStateList.valueOf(colour), null, background?.constantState?.newDrawable()?.mutate())
    isSoundEffectsEnabled = false
    setOnClickListener { onTap() }
}

fun Context.lineIcon(icon: Int, size: Int, tint: LineColour? = LineWords.words) = ImageView(this).apply {
    setImageResource(icon)
    if (tint != null) imageTintList = ColorStateList.valueOf(tint.of(context))
    scaleType = ImageView.ScaleType.FIT_CENTER
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    layoutParams = LinearLayout.LayoutParams(lineDp(size), lineDp(size))
}

fun Context.lineIconButton(
    label: CharSequence,
    icon: Int,
    size: Int = 24,
    tint: LineColour = LineWords.words,
    fill: LineColour? = null,
    onTap: () -> Unit,
) = lineIcon(icon, size, tint).apply {
    contentDescription = label
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    lineBox(label)
    val inset = context.lineDp((48 - size) / 2f)
    setPadding(inset, inset, inset, inset)
    layoutParams = LinearLayout.LayoutParams(context.lineDp(48), context.lineDp(48))
    background = context.lineShape(fill, 24)
    tap(tint, onTap)
}

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun View.inset(x: Int, y: Int) = setPadding(context.lineDp(x), context.lineDp(y), context.lineDp(x), context.lineDp(y))
internal fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
internal fun full() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)

/** Keep the semantics of platform controls such as switches while sharing the browser type scale. */
fun TextView.lineAppearance(type: LineType, tint: LineColour = LineWords.words) {
    lineText(text, type, tint.of(context), context.fonts())
}
