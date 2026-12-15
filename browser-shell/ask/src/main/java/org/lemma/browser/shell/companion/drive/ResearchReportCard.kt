// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.companion.dp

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
    fun view(context: Context, report: ResearchReport): LinearLayout {
        val palette = V12Tokens.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveEnabled = false
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            listOf(
                "Research report · ${report.researcher}",
                report.publicBrief,
                "Reported sources ${report.reportedPages} pages, ${report.reportedSites} sites",
                "Drive tabs opened 0",
                "Files sent to researcher None",
                "Source counts come from the chat. Lemma has not opened those pages.",
            ).forEach { line ->
                addView(TextView(context).apply {
                    text = line
                    isSaveEnabled = false
                    v12Text(palette.text, 15f, 400)
                    setPadding(0, context.dp(4), 0, context.dp(4))
                })
            }
        }
    }
}
