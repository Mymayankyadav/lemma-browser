// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.driveBelow

/** Host-reported counts are not a site receipt or evidence of browser activity. */
data class ResearchReport(
    val researcher: String,
    val publicBrief: String,
    val reportedPages: Int,
    val reportedSites: Int,
) {
    init { require(reportedPages >= 0 && reportedSites >= 0) }
}

object ResearchReportCard {
    fun view(context: Context, report: ResearchReport): LinearLayout = taskCard(context, cardTones(context)).apply {
        val tones = cardTones(context)
        isSaveEnabled = false
        words("Research report · ${report.researcher}", tones.info.ink, top = 0).caption(DriveIcon.FILE, tones.info.ink)
        words(report.publicBrief, tones.text, 16f, DriveFace.BOLD, 8)
        addView(View(context), context.driveBelow(4, 0))
        fact("Reported sources ${report.reportedPages} pages, ${report.reportedSites} sites", tones, label = "Reported sources")
        fact("Drive tabs opened 0", tones, label = "Drive tabs opened")
        fact("Files sent to researcher None", tones, label = "Files sent to researcher")
        words("Source counts come from the chat. Lemma has not opened those pages.", tones.muted, 14f)
    }
}
