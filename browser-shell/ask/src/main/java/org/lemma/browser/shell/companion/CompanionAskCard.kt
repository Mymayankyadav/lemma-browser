// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import org.lemma.browser.approvals.look.*
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Text
import java.time.Instant

/** The same question can appear in the conversation and in the peek. Only an explicit owner tap replies. */
internal class CompanionAskCard @JvmOverloads constructor(
    context: Context,
    private val palette: V12Palette,
    private val ask: CompanionAsk,
    private val peek: Boolean,
    private val now: () -> Instant,
    private val answered: () -> Boolean,
    private val canReply: () -> Boolean,
    private val reply: (String) -> Unit,
    expand: () -> Unit,
    useBar: Boolean = false,
) : LinearLayout(context) {
    private val controls = LinearLayout(context).apply { orientation = VERTICAL }
    private val state = TextView(context).apply {
        v12Text(palette.muted, 13f, 500)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (!answered() && !ask.expired(now())) postDelayed(this, 250)
        }
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(palette.sunken)
            cornerRadius = context.dp(16).toFloat()
        }
        if (useBar) {
            background = null
            state.lineAppearance(LineTypes.second, LineWords.quiet)
        }
        setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
        addView(TextView(context).apply {
            text = ask.question
            if (useBar) lineAppearance(LineTypes.read) else v12Text(palette.text, 16f, 600)
            if (peek) {
                minimumHeight = context.dp(48)
                setOnClickListener { expand() }
            }
        })
        addView(state)
        addView(controls)
        for (choice in ask.choices) {
            controls.addView(Button(context).apply {
                text = choice
                if (useBar) {
                    isAllCaps = false
                    isSingleLine = false
                    maxLines = Int.MAX_VALUE
                    ellipsize = null
                    lineAppearance(LineTypes.button)
                    background = context.lineShape(LineFill.tint, 26)
                    setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.dp(8)
                    }
                } else v12Button(palette, V12ButtonKind.OUTLINED)
                minimumHeight = context.dp(if (useBar) 52 else 48)
                setOnClickListener {
                    if (canReply() && ask.accepts(choice, now())) reply(choice)
                    refresh()
                }
            })
        }
        if (ask.allowText && !peek && !useBar) {
            val field = EditText(context).apply {
                setHint(R.string.b47e_reply_hint)
                v12Text(palette.text, 15f)
                setHintTextColor(palette.muted)
                minimumHeight = context.dp(48)
                filters = arrayOf(InputFilter.LengthFilter(4_000))
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            controls.addView(field)
            controls.addView(Button(context).apply {
                setText(R.string.companion_send)
                v12Button(palette, V12ButtonKind.PRIMARY)
                setOnClickListener {
                    val text = field.text.toString().trim()
                    if (canReply() && ask.accepts(text, now())) reply(text)
                    refresh()
                }
            })
        }
        refresh()
    }

    fun refresh() {
        val done = answered()
        val expired = ask.expired(now())
        val label = when {
            done -> R.string.b47e_answered
            expired -> R.string.b47e_not_answered
            else -> null
        }
        state.visibility = if (label == null) GONE else VISIBLE
        if (label != null && state.text.toString() != context.getString(label)) state.setText(label)
        controls.visibility = if (done || expired) GONE else VISIBLE
        val enabled = !done && !expired && canReply()
        for (index in 0 until controls.childCount) controls.getChildAt(index).isEnabled = enabled
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        tick.run()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
