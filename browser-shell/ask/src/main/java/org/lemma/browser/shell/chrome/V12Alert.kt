// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R

/**
 * B45: the stock AlertDialog of a Claude surface as a v12 sheet: title and Close in the head, an optional message and
 * view, then a quiet negative button and a primary positive one (48 high). The positive button keeps the platform id
 * `button1` and the negative `button2`, so existing checks and TalkBack names keep working.
 */
internal fun v12AlertSheet(
    activity: Activity,
    title: CharSequence,
    message: CharSequence? = null,
    view: View? = null,
    positive: Pair<CharSequence, () -> Unit>? = null,
    negative: CharSequence? = null,
): Dialog {
    val palette = V12Tokens.palette(activity)
    lateinit var dialog: Dialog
    val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(activity.v12Px(20), activity.v12Px(4), activity.v12Px(20), activity.v12Px(16))
        if (message != null) addView(TextView(activity).apply {
            text = message
            v12Text(palette.text, 15f)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = activity.v12Px(12) })
        if (view != null) addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = activity.v12Px(12) })
        if (positive != null || negative != null) addView(LinearLayout(activity).apply {
            gravity = android.view.Gravity.END
            if (negative != null) addView(Button(activity).apply {
                id = android.R.id.button2
                text = negative
                v12Button(palette, V12ButtonKind.OUTLINED)
                setOnClickListener { dialog.dismiss() }
            })
            if (positive != null) addView(Button(activity).apply {
                id = android.R.id.button1
                text = positive.first
                v12Button(palette, V12ButtonKind.PRIMARY)
                setOnClickListener {
                    dialog.dismiss()
                    positive.second()
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = activity.v12Px(8) })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    dialog = v12SheetDialog(activity, palette, title, activity.getString(R.string.b45_close), body, secure = false)
    return dialog
}
