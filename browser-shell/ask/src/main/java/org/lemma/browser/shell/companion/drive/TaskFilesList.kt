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
    /** Recreate a switch only from a confirmed host row, never the requested value. */
    internal fun readers(context: Context, choices: ReaderChoices, assistant: Assistant,
                         change: (DriveParticipant, Boolean, () -> Unit) -> Unit): LinearLayout =
        driveCard(context).apply {
            line("${choices.file.name} · ${choices.file.size} bytes · version ${choices.file.version}", true)
            line("Who gets it")
            for (person in choices.people) {
                val name = person.roleTitle(context, assistant)
                val on = person.ref in choices.allowed
                val row = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                addView(row)
                row.addView(context.lineWords(name, LineTypes.row), LinearLayout.LayoutParams(0, -2, 1f))
                val control = LinearLayout(context)
                row.addView(control)
                val toggle = LineButtons.toggle(context, name, on) { requested ->
                    control.removeAllViews()
                    control.addView(context.lineWords("Checking…", LineTypes.second, LineWords.quiet))
                    change(person, requested) {
                        if (row.isAttachedToWindow) {
                            control.removeAllViews()
                            control.addView(context.lineWords("Not confirmed", LineTypes.second, LineWords.alarmWords))
                        }
                    }
                }
                control.addView(toggle)
            }
        }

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
