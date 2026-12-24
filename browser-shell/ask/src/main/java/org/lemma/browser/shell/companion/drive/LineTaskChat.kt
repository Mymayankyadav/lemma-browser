// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.time.Instant

internal fun Dialog.dismissTaskSheet() {
    if (this is LineSheet) dismissImmediately() else dismiss()
}

internal fun Context.taskSheet(title: String, content: View) = LineSheet(this, title, content).apply {
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

internal fun DriveParticipant.speaker(context: Context, assistant: Assistant): String =
    if (role == ParticipantRole.MAIN) assistant.displayName(context) else name

internal fun DriveParticipant.roleTitle(context: Context, assistant: Assistant): String =
    if (role == ParticipantRole.MAIN && BrowserChromePreferences(context).lineLook) {
        when (assistant) {
            Assistant.OTHER -> assistant.displayName(context)
            else -> context.getString(R.string.line_main_app, assistant.displayName(context))
        }
    } else RolePicker.label(this)

internal fun chooseRecipient(
    context: Context,
    participants: List<DriveParticipant>,
    now: Instant,
    assistant: Assistant,
    chosen: (DriveParticipant) -> Unit,
): Dialog? {
    if (!BrowserChromePreferences(context).lineLook) return RolePicker.show(context, participants, now, chosen)
    val eligible = RolePicker.eligible(participants, now)
    if (eligible.isEmpty()) return null
    lateinit var dialog: LineSheet
    val rows = eligible.map { entry ->
        LineRows.row(context, entry.roleTitle(context, assistant), entry.scope.joinToString().ifBlank { null }) {
            if (dialog.acceptingInput) {
                dialog.dismissImmediately()
                chosen(entry)
            }
        }
    }
    dialog = context.taskSheet("Who should receive this?", LineRows.list(context, rows))
    return dialog.also { it.show() }
}

internal fun LinearLayout.organizeReply(
    destination: TextView, input: EditText, mention: Button, send: Button, participants: Button,
) {
    removeAllViews()
    setPadding(context.lineDp(10), context.lineDp(6), context.lineDp(10), context.lineDp(10))
    background = context.lineShape(LineFill.tint, 24)
    destination.lineAppearance(LineTypes.second, LineWords.quiet)
    addView(destination)
    input.apply {
        lineAppearance(LineTypes.read)
        isSaveFromParentEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        maxLines = 6
        minHeight = context.lineDp(52)
        background = context.lineShape(LineFill.sheet, 18)
        setHintTextColor(LineWords.quiet.of(context))
        setPadding(context.lineDp(14), context.lineDp(12), context.lineDp(14), context.lineDp(12))
    }
    addView(input, LinearLayout.LayoutParams(-1, -2))
    val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    mention.contentDescription = context.getText(R.string.line_task_recipient)
    mention.setPadding(0, 0, 0, 0)
    row.addView(mention, LinearLayout.LayoutParams(context.lineDp(52), -2))
    val small = context.lineLarge || resources.configuration.screenWidthDp < 360
    participants.lineAppearance(LineTypes.smallButton)
    participants.setPadding(context.lineDp(8), context.lineDp(10), context.lineDp(8), context.lineDp(10))
    if (!small) row.addView(participants, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = context.lineDp(6) })
    send.lineAppearance(LineTypes.button, LineWords.buttonWords)
    send.background = context.lineShape(LineFill.fieldButton, 26)
    row.addView(send, LinearLayout.LayoutParams(if (small) 0 else -2, -2, if (small) 1f else 0f).apply {
        marginStart = context.lineDp(6)
    })
    addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.lineDp(6) })
    if (small) addView(participants, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.lineDp(6) })
}
