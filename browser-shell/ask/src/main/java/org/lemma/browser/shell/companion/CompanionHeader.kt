// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Switch
import android.text.TextUtils
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Switch
import org.lemma.browser.shell.chrome.v12Text

/** The existing state control keeps its id and minutes; this is the group's secondary line. */
internal fun companionGroupLine(context: Context): TextView = TextView(context).apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    setPadding(context.dp(12), 0, context.dp(4), 0)
}

internal fun TextView.conversationGroup(palette: V12Palette, group: String, count: Int) {
    v12Text(palette.muted, 12f, 500)
    text = context.getString(R.string.b47e_group_tabs, group, count)
}

/** Keep is an attachment request, not a local claim that Claude is listening. */
internal fun companionKeepSwitch(
    context: Context, palette: V12Palette, listening: Boolean, enabled: Boolean, change: (Boolean) -> Unit,
): Switch = Switch(context).apply {
    setText(R.string.companion_keep)
    contentDescription = text
    v12Switch(palette)
    v12Text(palette.text, 15f, 500)
    minimumHeight = context.dp(52)
    gravity = Gravity.CENTER_VERTICAL
    setPaddingRelative(context.dp(16), 0, context.dp(16), 0)
    isChecked = listening
    isEnabled = enabled
    setOnCheckedChangeListener { _, checked -> change(checked) }
}

internal fun conversationVisibilityCopy(listening: Boolean): Int =
    if (listening) R.string.b47e_visible_listening else R.string.b47e_visible_handoff

internal fun companionOverflow(
    activity: Activity,
    entries: List<Pair<String, () -> Unit>>,
    listening: Boolean,
    keepEnabled: Boolean,
    change: (Boolean) -> Unit,
): Dialog {
    val palette = V12Tokens.palette(activity)
    lateinit var dialog: Dialog
    val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        entries.forEach { (label, run) ->
            addView(V12Row(activity, palette, null, label, height = 52).apply {
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener { dialog.dismiss(); run() }
            })
        }
        addView(companionKeepSwitch(activity, palette, listening, keepEnabled) { checked ->
            dialog.dismiss()
            change(checked)
        })
    }
    dialog = v12SheetDialog(activity, palette, activity.getString(R.string.b45_menu_title),
        activity.getString(R.string.b45_close), content, secure = false)
    return dialog
}

/** B51 disclosure is deliberately separate from the saved Personal Companion header. */
internal object PrivateCompanionHeader {
    const val TITLE = "Private · Not saved in Lemma"
    const val DISCLOSURE = "Like any external chat, Claude may retain information it processes under its own settings."
    fun tabLine(number: Int) = "Private tab $number · Live chat only"
}
