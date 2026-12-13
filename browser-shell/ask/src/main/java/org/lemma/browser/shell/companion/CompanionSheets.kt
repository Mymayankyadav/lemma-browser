// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.app.Dialog
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog

/** B45: the glyph each Add context kind wears in its v12 row (the icon set of the chrome has no other pictures). */
internal fun CompanionChip.v12Icon(): V12Icon = when (this) {
    CompanionChip.SELECTION -> V12Icon.LIST
    CompanionChip.ELEMENT -> V12Icon.SCAN
    CompanionChip.IMAGE -> V12Icon.IMAGE
    CompanionChip.VIDEO_MOMENT -> V12Icon.PLAY
    CompanionChip.AREA -> V12Icon.PREVIEW
    CompanionChip.WHOLE_PAGE -> V12Icon.GLOBE
    CompanionChip.FILE -> V12Icon.CAMERA
    CompanionChip.ANOTHER_TAB -> V12Icon.TABS
    CompanionChip.VISIBLE_TEXT -> V12Icon.READER
    CompanionChip.DRAWING -> V12Icon.EDIT
}

/**
 * B45: a list of choices as a v12 sheet (a dialog when wide), in place of the platform list dialog. Selecting a row closes
 * the sheet and then calls [onClick]; Close, Back and the scrim call [onDismiss] only.
 */
internal fun v12ChoiceSheet(
    activity: Activity,
    title: String,
    labels: List<String>,
    icons: List<V12Icon?>,
    onClick: (Int) -> Unit,
): Dialog {
    val palette = V12Tokens.palette(activity)
    lateinit var dialog: Dialog
    val list = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, activity.dp(12))
        labels.forEachIndexed { index, label ->
            addView(V12Row(activity, palette, icons.getOrNull(index), label, height = 52).apply {
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener {
                    dialog.dismiss()
                    onClick(index)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
    dialog = v12SheetDialog(activity, palette, title, activity.getString(R.string.b45_close), list, secure = false)
    return dialog
}
