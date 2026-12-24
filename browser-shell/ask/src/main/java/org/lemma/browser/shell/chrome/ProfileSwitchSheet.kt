// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.app.Dialog
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.profiles.TabProfileKind

internal class ProfileSwitchSheet(
    activity: Activity,
    from: TabProfileKind,
    tabNumber: String,
    onSwitch: () -> Unit,
    onDismiss: () -> Unit,
) {
    private val dialog: Dialog

    init {
        val privateMode = from == TabProfileKind.PRIVATE
        if (BrowserChromePreferences(activity).lineLook) {
            dialog = lineSwitch(activity, privateMode, onSwitch)
        } else {
            val palette = if (privateMode) V12Tokens.privatePalette(activity) else V12Tokens.palette(activity)
            val title = activity.getString(if (privateMode) R.string.b49_switch_personal_title else R.string.b49_switch_private_title)
            val content = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(activity.v12Px(V12Sheet.INSET), activity.v12Px(12), activity.v12Px(V12Sheet.INSET), activity.v12Px(16))
                val lines = listOf(
                    activity.getString(if (privateMode) R.string.b49_close_private_page else R.string.b49_close_personal_page, tabNumber),
                    activity.getString(R.string.b49_cancel_pending),
                    activity.getString(R.string.b49_keep_history),
                    activity.getString(R.string.b49_leave_other_tabs),
                )
                lines.forEach { line ->
                    addView(TextView(activity).apply {
                        text = line
                        v12Text(palette.text, V12Sheet.ROW_TITLE_SP)
                        setPadding(0, activity.v12Px(6), 0, activity.v12Px(6))
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            }
            dialog = v12SheetDialog(activity, palette, title, activity.getString(R.string.b49_stay), content, secure = privateMode)
            content.addView(Button(activity).apply {
                setText(if (privateMode) R.string.b49_switch_personal else R.string.b49_switch_private)
                v12Button(palette, V12ButtonKind.PRIMARY)
                setOnClickListener {
                    dialog.dismiss()
                    onSwitch()
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            content.addView(Button(activity).apply {
                setText(R.string.b49_stay)
                v12Button(palette, V12ButtonKind.OUTLINED)
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        dialog.setOnDismissListener { onDismiss() }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()
}

private fun lineSwitch(activity: Activity, fromPrivate: Boolean, commit: () -> Unit): Dialog = with(activity) {
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val title = getString(if (fromPrivate) R.string.line_make_personal else R.string.line_make_private)
    val sheet = LineSheet(this, title, column)
    if (fromPrivate) sheet.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    fun badge(private: Boolean) = LinearLayout(this).apply {
        gravity = android.view.Gravity.CENTER
        minimumHeight = lineDp(48)
        val tint = if (private) LineWords.violetWords else LineWords.words
        background = lineShape(if (private) LineFill.violetPale else LineFill.tint, 24)
        addView(lineIcon(if (private) Signs.drawable.line_icon_eyeoff else Signs.drawable.line_icon_user, 20, tint))
        addView(lineWords(getString(if (private) R.string.line_label_private else R.string.line_label_personal),
            LineTypes.chip, tint).apply { setPadding(lineDp(6), 0, 0, 0) })
    }
    val badges = LinearLayout(this).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        if (lineLarge) orientation = LinearLayout.VERTICAL
        fun cell() = if (lineLarge) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        addView(badge(fromPrivate), cell())
        addView(lineIcon(Signs.drawable.line_icon_next, 22).apply { if (lineLarge) rotation = 90f })
        addView(badge(!fromPrivate), cell())
    }
    column.addView(badges)
    val message = getString(if (fromPrivate) R.string.line_reopen_personal else R.string.line_reopen_private)
    column.addView(lineWords(message, LineType(18f, 24f, 520)).apply { setPadding(0, lineDp(16), 0, lineDp(12)) })
    val effects = listOf(R.string.line_same_position, R.string.line_other_pages,
        if (fromPrivate) R.string.line_starts_history else R.string.line_keeps_history)
    for (effect in effects) column.addView(LinearLayout(this).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, lineDp(4), 0, lineDp(4))
        addView(lineIcon(Signs.drawable.line_icon_check, 20))
        addView(lineWords(getString(effect), LineTypes.read).apply { setPadding(lineDp(8), 0, 0, 0) })
    })
    var decided = false
    val stay = LineButtons.button(this, getString(R.string.line_stay), LineButtons.Style.SECOND) {
        decided = true
        sheet.dismiss()
    }
    val label = getString(if (fromPrivate) R.string.line_to_personal else R.string.line_to_private)
    val change = LineButtons.button(this, label) {
        if (!decided) {
            decided = true
            sheet.dismiss()
            commit()
        }
    }
    column.addView(LineButtons.pair(this, stay, change), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = lineDp(18)
    })
    sheet
}
