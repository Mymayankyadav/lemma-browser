// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.text.TextUtils
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Palette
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
