// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.text.InputFilter
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

/** The visible editor uses the same per-group draft and native attachment actions as the ordinary panel. */
internal class LineComposer(
    context: Context,
    private val actions: CompanionPanel.Actions,
    choose: () -> Unit,
    private val sendTo: (CompanionAttachment) -> Unit,
    val attachment: CompanionAttachment,
    draft: String,
) : LinearLayout(context) {
    val bar = LineBar(context)
    private var changing = false
    private val app = attachment.assistant

    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        bar.editor.filters = arrayOf(InputFilter.LengthFilter(4_000))
        bar.editor.id = R.id.companion_compose
        val hint = context.getString(Signs.string.line_ask_app, app.displayName(context, true))
        bar.bind(LineBar.Model(
            mode = LineBar.Mode.BUBBLE, assistant = app, hint = hint,
            assistantTap = choose, assistantHold = choose,
            microphone = if (actions.voiceAvailable()) actions::voice else null,
            attach = actions::addContext,
            typed = { if (!changing) actions.draft(it) },
            submit = { sendTo(attachment) },
        ), draft)
        addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun draft(value: String, busy: Boolean) {
        val editor = bar.editor
        if (editor.text.toString() != value) {
            changing = true
            try {
                editor.setText(value)
                editor.setSelection(editor.length())
            } finally {
                changing = false
            }
        }
        editor.isEnabled = !busy
        bar.submission(context.getText(R.string.companion_send), !busy && validQuestion(value.trim()))
    }
}
