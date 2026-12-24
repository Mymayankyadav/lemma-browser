// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.BrowserError
import org.lemma.browser.shell.chrome.BrowserFailure
import org.lemma.browser.shell.chrome.browserErrorPage
import org.lemma.browser.shell.chrome.lineErrorPage
import org.lemma.browser.shell.chrome.LineRecovery

/** Compact ordinary load failure; security, rule and crash explanations retain their full existing page. */
internal fun miniLineErrorPage(activity: Activity, failure: BrowserFailure, retry: () -> Unit,
                              openFull: () -> Unit, back: () -> Unit): View = with(activity) {
    if (failure.type == BrowserError.CERTIFICATE) {
        return@with lineErrorPage(activity, failure, personal = false) { choice ->
            when (choice) {
                LineRecovery.BACK -> back()
                LineRecovery.RETRY -> retry()
                else -> Unit
            }
        }
    }
    if (failure.crashed || failure.type !in setOf(BrowserError.DNS, BrowserError.NETWORK)) {
        return@with browserErrorPage(this, failure, primaryAction = retry)
    }
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(lineDp(22), lineDp(22), lineDp(22), lineDp(22))
    }
    column.addView(lineWords(getString(R.string.line_mini_failed), LineType(24f, 29f, 660), balanced = true).apply {
        id = R.id.browser_error_title
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    column.addView(lineWords(getString(R.string.line_mini_failed_note), LineType(18f, 24f, 460)),
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = lineDp(4) })
    fun button(label: Int, secondary: Boolean, action: () -> Unit) =
        LineButtons.button(this, getString(label), if (secondary) LineButtons.Style.SECOND else LineButtons.Style.MAIN, action).apply {
            minimumHeight = lineDp(50)
            setPadding(lineDp(22), lineDp(6), lineDp(22), lineDp(6))
            background = lineShape(if (secondary) null else if (lineNight) LineFill.marigold else LineFill.button,
                25, if (secondary) LineEdge.outline else null)
        }
    val actions = LinearLayout(this).apply {
        orientation = if (lineLarge) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        addView(button(R.string.line_retry, false, retry).apply { id = R.id.browser_error_action },
            LinearLayout.LayoutParams(if (lineLarge) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT))
        addView(button(R.string.line_mini_open_full, true, openFull),
            LinearLayout.LayoutParams(if (lineLarge) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT).apply {
                if (lineLarge) topMargin = lineDp(10) else marginStart = lineDp(10)
            })
    }
    column.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = lineDp(14) })
    // Retain the existing diagnostic disclosure whenever the engine supplied an actual reason or code.
    val reason = listOfNotNull(failure.reason, failure.code?.let { getString(R.string.browser_gecko_error, it) })
        .joinToString("\n")
    if (reason.isNotBlank()) {
        val details = lineWords(reason, LineTypes.second, LineWords.quiet).apply {
            id = R.id.browser_error_reason
            visibility = View.GONE
        }
        column.addView(LineButtons.button(this, getString(R.string.browser_details), LineButtons.Style.NOTE) {
            details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }.apply { id = R.id.browser_error_details },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = lineDp(8) })
        column.addView(details, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    ScrollView(this).apply {
        id = R.id.browser_error_page
        isFillViewport = true
        setBackgroundColor(LineFill.ground.of(context))
        addView(column, MATCH_PARENT, WRAP_CONTENT)
    }
}
