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
internal fun Activity.lineChoice(
    available: Boolean, opener: View?, openPage: (() -> Unit)?, task: (() -> Unit)?,
    siteDisallows: Boolean, copy: () -> Unit,
): LineSheet {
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
    val rows = buildList<View> {
        if (available) {
            add(recipient(R.string.line_who_claude))
            add(recipient(R.string.line_who_codex))
        } else if (openPage != null) {
            add(LineRows.row(this@lineChoice, getText(R.string.line_list_open),
                icon = Signs.drawable.line_icon_search, onTap = openPage))
        } else add(LineRows.row(this@lineChoice, getText(R.string.line_who_unavailable)))
        if (task != null) add(LineRows.row(this@lineChoice, getText(R.string.line_ask_task),
            icon = Signs.drawable.line_icon_book, onTap = task))
    }
    val heading = if (openPage == null) title else getText(Signs.string.line_unnamed)
    val detailId = when {
        siteDisallows -> R.string.companion_never
        openPage != null -> R.string.line_ask_none
        else -> R.string.line_who_detail
    }
    return LineSheet(this, heading, LineRows.list(this, rows), getText(detailId), opener = opener)
}

internal fun Activity.copyConnectPrompt(code: String): Boolean {
    if (!CompanionWire.validCode(code)) return false
    val clip = ClipData.newPlainText(getString(R.string.line_who_copy), getString(R.string.line_who_request, code))
    clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE_CLIP_EXTRA, true) }
    return runCatching {
        checkNotNull(getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
    }.isSuccess
}
