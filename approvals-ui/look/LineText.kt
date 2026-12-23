// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.util.TypedValue
import android.widget.TextView
import kotlin.math.roundToInt

data class LineType(
    val size: Float,
    val lineHeight: Float,
    val weight: Int = 400,
    val spacing: Float = 0f,
    val serif: Boolean = false,
    val italic: Boolean = false,
)

object LineTypes {
    val page = LineType(28f, 32f, 640, -.42f)
    val sheet = LineType(25f, 30f, 640, -.375f)
    val assistant = LineType(22f, 27f, 660)
    val section = LineType(18f, 23f, 640, -.18f)
    val row = LineType(18f, 23f, 600)
    val second = LineType(16f, 21f, 400)
    val button = LineType(18f, 21f, 620)
    val smallButton = LineType(17f, 21f, 620)
    val chip = LineType(17f, 20f, 580)
    val read = LineType(18f, 24f, 400)
    val title = LineType(19f, 23f, 600, serif = true)
}

fun TextView.lineText(words: CharSequence, type: LineType, colour: Int, fonts: LineFonts) {
    typeface = fonts.of(type)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, type.size)
    letterSpacing = type.spacing / type.size
    setTextColor(colour)
    includeFontPadding = false
    if (Build.VERSION.SDK_INT >= 28) isFallbackLineSpacing = false
    text = lineContent(words, lineHeightPixels(type))
}

internal fun TextView.lineHeightPixels(type: LineType): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, type.lineHeight, resources.displayMetrics).roundToInt()

internal fun lineContent(words: CharSequence, height: Int) = SpannableString(words).apply {
    setSpan(SharedLineHeight(height), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
}

class LineFonts(private val context: Context, private val sans: Int, private val serif: Int, private val serifItalic: Int) {
    private val made = HashMap<Triple<Int, Int, Boolean>, Typeface>()

    fun of(type: LineType): Typeface {
        val file = if (!type.serif) sans else if (type.italic) serifItalic else serif
        return made.getOrPut(Triple(file, type.weight, type.italic)) {
            Paint().run {
                typeface = context.resources.getFont(file)
                fontVariationSettings = "'wght' ${type.weight}"
                typeface
            }
        }
    }
}

private class SharedLineHeight(private val high: Int) : LineHeightSpan {
    override fun chooseHeight(
        text: CharSequence, start: Int, end: Int, spanStart: Int, lineTop: Int, metrics: Paint.FontMetricsInt,
    ) {
        val rest = high - (metrics.descent - metrics.ascent)
        val above = Math.floorDiv(rest, 2)
        metrics.ascent -= above
        metrics.descent += rest - above
        metrics.top = metrics.ascent
        metrics.bottom = metrics.descent
    }
}
