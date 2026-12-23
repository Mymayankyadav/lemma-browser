// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineAppearance
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineShape

internal fun Button.questionStyle(primary: Boolean, danger: Boolean) {
    lineDriveControl(text.toString())
    val ink = when {
        primary -> LineWords.buttonWords
        danger -> LineWords.alarmWords
        else -> LineWords.words
    }
    background = context.lineShape(when {
        primary -> LineFill.button
        danger -> LineFill.hibiscusPale
        else -> LineFill.tint
    }, 26)
    lineAppearance(LineTypes.button, ink)
    val enabled = ink.of(context)
    setTextColor(ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf((enabled and 0xffffff) or 0x66000000, enabled),
    ))
}

/** Keep the countdown and Stop fixed while the actual question, review and decisions scroll. */
internal fun DriveChrome.lineQuestionHeader(
    caption: String,
    clientName: String,
    clock: TextView?,
    stopAction: () -> Unit,
    activation: (KeyEvent) -> Boolean,
): LinearLayout = stack().apply {
    if (clock != null) tag = caption
    addView(horizontal().apply {
        setPadding(dp(20), dp(12), dp(14), dp(10))
        gravity = Gravity.CENTER_VERTICAL
        addView(clock ?: heading(caption), LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f).apply {
            marginEnd = dp(8)
        })
        if (clock != null) clock.apply {
            maxLines = Int.MAX_VALUE
            maxWidth = Int.MAX_VALUE
            ellipsize = null
        }
        addView(button("Stop", "Stop $clientName's drive session", danger = true, press = stopAction).apply {
            val side = context.lineDp(8)
            setPadding(side, paddingTop, side, paddingBottom)
            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) view.performClick()
                true
            }
            setOnKeyListener { view, _, event -> activation(event) && view.performClick() }
        }, LinearLayout.LayoutParams(DriveChrome.WRAP, DriveChrome.WRAP))
    }, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
}
