// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import org.lemma.browser.core.R

object LineButtons {
    enum class Style { MAIN, FIELD, SECOND, NOTE, STOP, CHIP, CHOSEN }

    fun button(context: Context, words: CharSequence, style: Style = Style.MAIN, onTap: () -> Unit): View {
        val small = style == Style.NOTE
        val chip = style == Style.CHIP || style == Style.CHOSEN
        val side = if (small || chip) 48 else 52
        val title = when {
            chip -> LineTypes.chip
            small -> LineTypes.smallButton
            else -> LineTypes.button
        }
        val fill = when (style) {
            Style.MAIN -> if (context.lineNight) LineFill.marigold else LineFill.button
            Style.STOP, Style.FIELD -> LineFill.fieldButton
            Style.CHOSEN -> LineFill.chosen
            else -> null
        }
        val colour = when (fill) {
            LineFill.marigold -> LineWords.onGold
            LineFill.button, LineFill.fieldButton, LineFill.chosen -> LineWords.buttonWords
            else -> LineWords.words
        }
        val edge = when (style) {
            Style.CHIP -> LineEdge.chipEdge
            Style.NOTE, Style.SECOND -> LineEdge.outline
            else -> null
        }
        return context.row().apply {
            minimumHeight = context.lineDp(side)
            minimumWidth = context.lineDp(48)
            inset(if (style == Style.STOP) 0 else 20, 0)
            lineBox(words)
            gravity = Gravity.CENTER
            background = context.lineShape(fill, side / 2, edge)
            if (style == Style.CHOSEN) {
                val sign = context.lineIcon(R.drawable.line_icon_check_26, 18, colour)
                (sign.layoutParams as LinearLayout.LayoutParams).marginEnd = context.lineDp(6)
                addView(sign)
            }
            addView(context.lineWords(words, title, colour).apply { gravity = Gravity.CENTER })
            tap(colour, onTap)
        }
    }

    fun pair(context: Context, primary: View, second: View?) = context.column().apply {
        val stack = context.lineLarge
        if (!stack) orientation = LinearLayout.HORIZONTAL
        addView(primary, if (stack) full() else weight())
        if (second != null) addView(second, (if (stack) full() else weight()).apply {
            if (stack) topMargin = context.lineDp(10) else marginStart = context.lineDp(10)
        })
    }

    fun tile(context: Context, label: CharSequence, icon: Int, onTap: () -> Unit) = context.column().apply {
        lineBox(label)
        minimumHeight = context.lineDp(80)
        gravity = Gravity.CENTER
        background = context.lineShape(LineFill.tint, 24)
        addView(context.lineIcon(icon, 25).lineBox("icon of $label"))
        addView(context.lineWords(label, LineType(16f, 19f, 600)).apply { gravity = Gravity.CENTER },
            full().apply { topMargin = context.lineDp(6) })
        tap(LineWords.words, onTap)
    }

    fun field(context: Context, label: CharSequence, initial: String = "") = EditText(context).apply {
        lineBox(label)
        hint = label
        setHintTextColor(LineWords.quiet.of(context))
        minimumHeight = context.lineDp(58)
        inset(16, 0)
        background = context.lineShape(null, 18, LineEdge.fieldEdge)
        lineText(initial, LineType(20f, 21f, 600), LineWords.words.of(context), context.fonts())
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    fun toggle(context: Context, label: CharSequence, initial: Boolean, change: (Boolean) -> Unit): View =
        object : FrameLayout(context) {
            private var checked = initial
            private val clock = LineClock(this)
            private val track = FrameLayout(context)
            private val knob = context.lineIcon(R.drawable.line_icon_check_30, 17)
            init {
                lineBox(label)
                contentDescription = label
                minimumHeight = context.lineDp(48)
                addView(track, LayoutParams(context.lineDp(58), context.lineDp(34), Gravity.CENTER))
                val size = context.lineDp(26)
                track.addView(knob, LayoutParams(size, size, Gravity.START or Gravity.CENTER_VERTICAL))
                drawState(false)
                tap(LineWords.words) {
                    checked = !checked
                    change(checked)
                    drawState(true)
                }
            }

            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.className = Switch::class.java.name
                info.isCheckable = true
                info.isChecked = checked
            }

            private fun drawState(animate: Boolean) {
                track.background = context.lineShape(if (checked) LineFill.chosen else LineFill.tint2, 17)
                knob.setImageResource(if (checked) R.drawable.line_icon_check_30 else R.drawable.line_icon_minus_30)
                knob.setColorFilter((if (checked) LineWords.knobOn else LineWords.knobOff).of(context))
                knob.background = context.lineShape(LineFill.knob, 13)
                val p = context.lineDp(if (checked) 4.5 else 5.5)
                knob.setPadding(p, p, p, p)
                val origin = knob.translationX
                val target = context.lineDp(if (checked) 28 else 4).toFloat()
                if (animate) clock.play("switch", "kn" to { t -> knob.translationX = origin + (target - origin) * t })
                else knob.translationX = target
            }
        }

    fun slider(context: Context, label: CharSequence, max: Int, initial: Int, change: (Int) -> Unit) =
        context.row().apply {
            val slider = SeekBar(context).apply {
                contentDescription = label
                lineBox(label)
                minimumHeight = context.lineDp(48)
                this.max = max
                progress = initial
                progressDrawable = context.lineShape(LineFill.slider, 4).apply { setSize(0, context.lineDp(7)) }
                val diameter = context.lineDp(32)
                thumb = context.lineShape(LineFill.marigold, 16, LineEdge.outline, 3).apply { setSize(diameter, diameter) }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) = change(progress)
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                })
            }
            fun step(icon: Int, amount: Int) = context.lineIconButton(label, icon, fill = LineFill.tint) {
                slider.progress += amount
            }.apply { layoutParams = LinearLayout.LayoutParams(context.lineDp(52), context.lineDp(52)) }
            addView(step(R.drawable.line_icon_minus, -1))
            addView(slider, weight())
            addView(step(R.drawable.line_icon_plus, 1))
        }

    fun exact(context: Context, words: CharSequence, label: CharSequence, copy: () -> Unit) = context.row().apply {
        background = context.lineShape(LineFill.raisedBox, 18)
        inset(16, 8)
        addView(context.lineWords(words, LineTypes.read), weight())
        addView(context.lineIconButton(label, R.drawable.line_icon_copy, onTap = copy))
    }
}
