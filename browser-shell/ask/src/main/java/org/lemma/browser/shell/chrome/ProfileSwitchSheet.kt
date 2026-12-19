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
        dialog.setOnDismissListener { onDismiss() }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()
}
