// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.Dialog
import android.text.format.Formatter
import android.view.WindowManager
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

/** Saving remains an explicit action. The request owner retains responsibility for the response body. */
internal fun Activity.lineSave(
    file: DownloadResponse, privateMode: Boolean, cancel: () -> Unit, save: () -> Unit,
): Dialog {
    val image = file.mimeType.startsWith("image/")
    val pdf = file.mimeType == "application/pdf"
    val heading = when {
        privateMode -> R.string.b49_save_title
        pdf -> R.string.line_file_pdf
        else -> R.string.browser_download
    }
    val size = file.totalBytes?.takeIf { it >= 0 }?.let { Formatter.formatFileSize(this, it) }
        ?: getString(R.string.b49_unknown_size)
    val detail = if (privateMode) size else listOfNotNull(size, file.sourceHost).joinToString(" · ")
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    body.addView(LineRows.row(this, file.name, detail,
        if (image) Signs.drawable.line_icon_image else Signs.drawable.line_icon_file))
    val label = when {
        !privateMode -> R.string.line_file_save_here
        image -> R.string.b49_save_image
        else -> R.string.b49_save_file
    }
    val confirm = LineButtons.button(this, getString(label), onTap = save)
    val decline = LineButtons.button(this, getString(android.R.string.cancel), LineButtons.Style.SECOND, cancel)
    return LineSheet(this, getString(heading), body, footer = LineButtons.pair(this, confirm, decline)).apply {
        if (privateMode) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
