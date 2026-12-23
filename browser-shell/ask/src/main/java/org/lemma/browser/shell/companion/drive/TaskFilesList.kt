// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.companion.dp
import java.time.Duration
import java.time.Instant

object TaskFilesList {
    fun view(context: Context, files: List<StagedFile>, now: Instant): LinearLayout {
        val palette = V12Tokens.palette(context)
        val modern = BrowserChromePreferences(context).lineLook
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveEnabled = false
            files.filter { now < it.expiresAt }.forEach { file ->
                val remaining = Duration.between(now, file.expiresAt)
                val hours = remaining.toHours()
                val time = if (hours >= 1) "$hours hours left" else "${maxOf(1L, remaining.toMinutes())} minutes left"
                addView(TextView(context).apply {
                    text = file.name
                    isSaveEnabled = false
                    if (modern) lineAppearance(LineTypes.row) else v12Text(palette.text, 15f, 600)
                    setPadding(0, context.dp(8), 0, 0)
                })
                addView(TextView(context).apply {
                    text = "Saved by ${file.savedBy} · $time"
                    isSaveEnabled = false
                    if (modern) lineAppearance(LineTypes.second, LineWords.quiet) else v12Text(palette.muted, 13f, 400)
                })
            }
        }
    }
}
