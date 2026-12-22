// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.companion.dp
import java.time.Duration
import java.time.Instant

internal fun driveCard(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    isSaveFromParentEnabled = false
    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
}
internal fun LinearLayout.line(value: String, heading: Boolean = false): TextView = TextView(context).apply {
    text = value
    isSaveEnabled = false
    cardTones(context).let { driveText(if (heading) it.text else it.muted, if (heading) 16f else 15f, if (heading) DriveFace.BOLD else DriveFace.BODY) }
    setPadding(0, context.dp(4), 0, context.dp(4))
}.also(::addView)
internal fun LinearLayout.control(value: String, run: () -> Unit): Button = DriveButton(context).apply {
    text = value
    look(cardTones(context), DriveButtonKind.OUTLINED)
    isSaveEnabled = false
    setOnClickListener { run() }
}.also {
    if (orientation == LinearLayout.VERTICAL) addView(it, context.driveBelow(8))
    else addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = context.dp(8) })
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
