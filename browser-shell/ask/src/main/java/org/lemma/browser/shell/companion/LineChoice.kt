// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineRows
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineLarge
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.SENSITIVE_CLIP_EXTRA

/** A request for a code starts only on a tap. Neither row opens another app. */
internal fun Activity.lineChoice(available: Boolean, opener: View?, copy: () -> Unit): LineSheet {
    val title = getText(R.string.line_who_title)
    val copyTitle = getText(R.string.line_who_copy)
    val detail = getText(R.string.line_who_paste)
    fun recipient(label: Int): View {
        val app = getText(label)
        val action = LineButtons.button(this, copyTitle, LineButtons.Style.NOTE, copy).apply {
            contentDescription = getString(R.string.line_who_copy_for, app)
        }
        val stack = lineLarge || resources.configuration.screenWidthDp < 365
        val row = LineRows.row(this, app, detail, Signs.drawable.line_icon_chat, end = action.takeUnless { stack })
        row.minimumHeight = lineDp(70)
        if (!stack) return row
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, lineDp(10))
            addView(row, -1, -2)
            addView(action, -1, -2)
        }
    }
    val rows = if (available) listOf(recipient(R.string.line_who_claude), recipient(R.string.line_who_codex))
        else listOf(LineRows.row(this, getText(R.string.line_who_unavailable)))
    return LineSheet(this, title, LineRows.list(this, rows), getText(R.string.line_who_detail), opener = opener)
}

internal fun Activity.copyConnectPrompt(code: String): Boolean {
    if (!CompanionWire.validCode(code)) return false
    val clip = ClipData.newPlainText(getString(R.string.line_who_copy), getString(R.string.line_who_request, code))
    clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE_CLIP_EXTRA, true) }
    return runCatching {
        checkNotNull(getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
    }.isSuccess
}
