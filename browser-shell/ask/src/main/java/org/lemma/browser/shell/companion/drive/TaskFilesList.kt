// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import java.time.Duration
import java.time.Instant

object TaskFilesList {
    fun view(context: Context, files: List<StagedFile>, now: Instant): LinearLayout {
        val tones = cardTones(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveEnabled = false
            files.filter { now < it.expiresAt }.forEach { file ->
                val remaining = Duration.between(now, file.expiresAt)
                val hours = remaining.toHours()
                val time = if (hours >= 1) "$hours hours left" else "${maxOf(1L, remaining.toMinutes())} minutes left"
                boxed(DriveIcon.FILE, tones.info, 40, 10) {
                    words(file.name, tones.text, 16f, DriveFace.BOLD, 0)
                    words("Saved by ${file.savedBy} · $time", tones.muted, 14f, top = 0)
                }
            }
        }
    }
}
