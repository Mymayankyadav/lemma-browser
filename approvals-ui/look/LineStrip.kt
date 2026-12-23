// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.core.R

/** Stop stays outside the scrolling description and remains actionable throughout the strip's lifetime. */
class LineStrip @JvmOverloads constructor(
    context: Context,
    state: State,
    title: CharSequence,
    detail: CharSequence,
    action: CharSequence?,
    onAction: (() -> Unit)?,
    stop: () -> Unit,
    progress: View? = null,
    extra: View? = null,
    nativeAction: Button? = null,
    nativeStop: Button? = null,
) : LinearLayout(context) {
    enum class State(val colour: LineColour, val words: LineColour) {
        WORK(LineFill.claude, LineWords.claudeWords),
        NEEDS_OWNER(LineFill.hibiscus, LineWords.white),
        OWNER(LineFill.bar, LineWords.barWords),
        READ(LineFill.leaf, LineWords.white),
    }

    internal val copy = context.column()
    internal val explanation = context.lineWords(detail, LineTypes.second, state.words)

    init {
        orientation = VERTICAL
        setBackgroundColor(state.colour.of(context))
        setPadding(context.lineDp(16), context.lineDp(12), context.lineDp(16), context.lineDp(18))
        val text = context.column().apply {
            addView(context.row().apply {
                addView(copy.apply {
                    addView(context.lineWords(title, LineType(21f, 26f, 660), state.words), full())
                    addView(explanation, full().apply {
                        topMargin = context.lineDp(2)
                    })
                }, weight())
                if (progress != null) addView(progress)
            }, full())
            if (extra != null) addView(extra, full().apply { topMargin = context.lineDp(23) })
        }
        addView(ScrollView(context).apply { addView(text) }, full().apply { weight = 1f })
        addView(context.row().apply {
            if (nativeAction != null) {
                addView(nativeAction, weight())
            } else if (action != null && onAction != null) {
                addView(LineButtons.button(context, action, LineButtons.Style.FIELD, onAction), weight())
            }
            val label = context.getText(R.string.line_stop)
            val stopButton = nativeStop ?: LineButtons.button(context, label, LineButtons.Style.STOP, stop)
            // At large type reserve the actual width of the owner's Stop.
            val stopWidth = maxOf(context.lineDp(84), nativeStop?.let {
                kotlin.math.ceil(it.paint.measureText(it.text.toString())).toInt() + it.paddingLeft + it.paddingRight
            } ?: 0)
            addView(stopButton, LayoutParams(if (childCount == 0) LayoutParams.MATCH_PARENT else stopWidth,
                LayoutParams.WRAP_CONTENT).apply { marginStart = if (childCount > 0) context.lineDp(10) else 0 })
        }, full().apply { topMargin = context.lineDp(10) })
    }

    companion object {
        fun progress(context: Context, state: State, done: Int, total: Int, label: CharSequence, tap: () -> Unit) =
            ImageView(context).apply {
                lineBox(label)
                contentDescription = label
                val density = resources.displayMetrics.density
                val ink = state.words.of(context)
                val gold = state == State.WORK
                val now = (if (gold) LineWords.loopDot else LineWords.gold).of(context)
                val next = (if (gold) LineWords.stepNext else LineWords.stepNextLight).of(context)
                val drawable = when {
                    total > 6 -> LineShareDrawable(LineShare(done, total), density, ink, now, next)
                    else -> LineLoopsDrawable(if (state == State.READ) LineLoops.reading(done, total)
                        else LineLoops.steps(done, total), density, ink, ink, now, next)
                }
                setImageDrawable(drawable)
                minimumHeight = context.lineDp(48)
                minimumWidth = context.lineDp(48)
                this.tap(state.words, tap)
            }
    }
}
