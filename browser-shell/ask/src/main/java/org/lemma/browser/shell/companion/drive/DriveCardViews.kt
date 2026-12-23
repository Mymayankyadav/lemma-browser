// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.companion.dp
import java.time.Duration
import java.time.Instant

internal fun driveCard(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    isSaveFromParentEnabled = false
    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    if (BrowserChromePreferences(context).lineLook) {
        background = context.lineShape(LineFill.sheet, 20)
        setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(16))
    } else setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
}
internal fun LinearLayout.line(value: String, heading: Boolean = false): TextView = TextView(context).apply {
    text = value
    isSaveEnabled = false
    if (BrowserChromePreferences(context).lineLook) lineAppearance(if (heading) LineTypes.section else LineTypes.read)
    else v12Text(V12Tokens.palette(context).text, if (heading) 16f else 15f, if (heading) 600 else 400)
    setPadding(0, context.dp(4), 0, context.dp(4))
}.also(::addView)
internal fun LinearLayout.control(value: String, run: () -> Unit): Button = Button(context).apply {
    text = value
    if (BrowserChromePreferences(context).lineLook) lineControl()
    else v12Button(V12Tokens.palette(context), V12ButtonKind.OUTLINED)
    isSaveEnabled = false
    setOnClickListener { run() }
}.also(::addView)
internal fun Button.lineControl() {
    isAllCaps = false
    isSingleLine = false
    maxLines = Int.MAX_VALUE
    ellipsize = null
    minHeight = context.dp(52)
    minimumHeight = minHeight
    minimumWidth = context.dp(48)
    background = context.lineShape(null, 26, LineEdge.outline)
    setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
    lineAppearance(LineTypes.button)
}

internal fun timeLeft(now: Instant, ends: Instant): String {
    val seconds = Duration.between(now, ends).seconds
    return if (seconds <= 0) "Expired" else if (seconds < 60) "$seconds seconds left"
    else "${(seconds + 59) / 60} minutes left"
}

/** Retire the visible affordance on expiration or supersession, not only when tapped. */
internal fun android.view.View.retireWhen(unavailable: () -> Boolean) {
    val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (unavailable()) visibility = android.view.View.GONE
            else postDelayed(this, 1000)
        }
    }
    addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: android.view.View) { post(tick) }
        override fun onViewDetachedFromWindow(v: android.view.View) { removeCallbacks(tick) }
    })
}
