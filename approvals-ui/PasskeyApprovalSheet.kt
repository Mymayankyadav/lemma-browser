// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.agent.approval.PasskeyPrompt

internal class PasskeySheet(
    val title: String,
    val content: LinearLayout,
    private val prompt: PasskeyPrompt,
    private val approve: Button,
    private val yourTurn: Button,
    private val block: Button,
    private val approvalClock: TextView,
    private val codeClock: TextView?,
    private val status: TextView,
) {
    fun tick(now: Long) {
        approve.isEnabled = prompt.canChoose(PasskeyChoice.APPROVE)
        yourTurn.isEnabled = prompt.canChoose(PasskeyChoice.YOUR_TURN)
        block.isEnabled = prompt.canChoose(PasskeyChoice.BLOCK)
        approvalClock.countdown("Approval time left", prompt.expiresAtMs - now)
        if (codeClock != null) codeClock.countdown("Code expires in", checkNotNull(prompt.codeTimeLeftMs()))
        val message = if (prompt.signing) "Waiting for passkey confirmation" else ""
        if (status.text.toString() != message) status.text = message
        status.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun TextView.countdown(label: String, remaining: Long) {
        val seconds = ((remaining + 999L) / 1_000L).coerceAtLeast(0)
        val time = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        val caption = if (codeClock === this && seconds == 0L) "Code expired" else "$label $time"
        if (text.toString() == caption) return
        text = caption
        contentDescription = if (caption == "Code expired") caption else "$label, ${seconds / 60} minutes ${seconds % 60} seconds"
    }
}

internal fun DriveChrome.createPasskeySheet(
    prompt: PasskeyPrompt,
    client: String,
    task: String,
    stop: () -> Unit,
    choose: (PasskeyChoice) -> Unit,
): PasskeySheet {
    val details = prompt.summary.details
    val site = prompt.summary.origin.value.removePrefix("https://")
    val fill = details is ApprovalDetails.Code || details is ApprovalDetails.Password
    val title = when (details) {
        is ApprovalDetails.Order -> "Place order for ${details.total} on $site?"
        is ApprovalDetails.Send -> "Send this message on $site?"
        is ApprovalDetails.AccountCreate -> "Create an account on $site?"
        is ApprovalDetails.AccountChange -> "Change an account setting on $site?"
        is ApprovalDetails.Delete -> "Delete on $site?"
        is ApprovalDetails.Code -> "Code needed for $site"
        ApprovalDetails.Password -> "Sign in to $site"
    }
    val content = panel()
    content.addView(horizontal().apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        addView(label("$client paused before this step", LemmaTokens.Type.caption, palette.trustAi, bold = true),
            LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
        addView(button("Stop", "Stop $client's drive session", danger = true, press = stop))
    })
    content.addView(heading(title).apply { setPadding(0, dp(10), 0, dp(10)) })

    val fields = stack().apply {
        background = round(palette.surfaceRaised, LemmaTokens.Shape.radius3, palette.borderSubtle)
        setPadding(dp(12), dp(4), dp(12), dp(4))
    }
    val codeClock = if (details is ApprovalDetails.Code) {
        label("", LemmaTokens.Type.caption, palette.textSecondary).apply {
            setPadding(dp(0), dp(7), dp(0), dp(7))
        }
    } else null
    when (details) {
        is ApprovalDetails.Order -> {
            fieldRow(fields, "Items", details.items.joinToString("\n"))
            fieldRow(fields, "Payment method", details.paymentLabel)
            fieldRow(fields, "Delivery", details.deliveryLabel)
            fieldRow(fields, "Total", details.total)
        }
        is ApprovalDetails.Send -> {
            if (details.to.isNotEmpty()) fieldRow(fields, "To", details.to.joinToString("\n"))
            if (details.cc.isNotEmpty()) fieldRow(fields, "Cc", details.cc.joinToString("\n"))
            if (details.bcc.isNotEmpty()) fieldRow(fields, "Bcc", details.bcc.joinToString("\n"))
            fieldRow(fields, "Subject", details.subject)
            fieldRow(fields, "Message preview", details.firstLines)
        }
        is ApprovalDetails.AccountCreate -> fieldRow(fields, "New account", details.account)
        is ApprovalDetails.AccountChange -> {
            fieldRow(fields, "Setting", details.setting)
            fieldRow(fields, "New value", details.value ?: "••••", masked = details.value == null)
        }
        is ApprovalDetails.Delete -> fieldRow(fields, "Delete", details.objects.joinToString("\n"))
        is ApprovalDetails.Code -> {
            fieldRow(fields, "SMS sender", details.sender)
            fieldRow(fields, "One-time code", "••••••", masked = true)
            fields.addView(checkNotNull(codeClock))
        }
        ApprovalDetails.Password -> {
            fieldRow(fields, "Saved password", "••••••", masked = true)
            fields.addView(label("Your password manager fills this field.", LemmaTokens.Type.caption, palette.textSecondary))
        }
    }
    content.addView(fields, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    val reason = stack().apply {
        background = round(palette.surfaceMuted, LemmaTokens.Shape.radius3)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        addView(heading("Why $client is asking"))
        addView(label(task.ifBlank { "This session has no task description." }, LemmaTokens.Type.supporting, palette.textSecondary))
    }
    content.addView(reason, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP).apply { topMargin = dp(12) })

    val approveLabel = if (fill) "Fill with passkey" else "Approve with passkey"
    val yourTurnLabel = if (fill) "I'll type it" else "I'll do it myself"
    val blockLabel = if (fill) "Not my request" else "Don't"
    val approve = button(approveLabel, "$approveLabel. $title", primary = true) {
        choose(PasskeyChoice.APPROVE)
    }
    val yourTurn = button(yourTurnLabel, "$yourTurnLabel, your turn") { choose(PasskeyChoice.YOUR_TURN) }
    val block = button(blockLabel, "$blockLabel, block this step", danger = true) { choose(PasskeyChoice.BLOCK) }
    content.addView(approve, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP).apply { topMargin = dp(12) })
    content.addView(horizontal().apply {
        addView(yourTurn, LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
        addView(block, LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f).apply { marginStart = dp(8) })
    }, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP).apply { topMargin = dp(8) })
    val clock = label("", LemmaTokens.Type.caption, palette.textSecondary, mono = true).apply {
        setPadding(0, dp(9), 0, 0)
    }
    content.addView(clock)
    val status = label("", LemmaTokens.Type.caption, palette.textSecondary).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    content.addView(status)
    return PasskeySheet(title, content, prompt, approve, yourTurn, block, clock, codeClock, status)
}
