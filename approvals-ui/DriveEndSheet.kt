// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R

object DriveEndSheet {
    fun view(context: Context, privateCount: Int, close: () -> Unit, openTaskChat: () -> Unit,
             personalTabs: List<DriveGroupRow> = emptyList()): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            addView(TextView(context).apply { text = context.getString(R.string.b50_end_disclosure) })
            personalRows(context, personalTabs).forEach { addView(it) }
            var ended = false
            fun finish(open: Boolean) {
                if (ended) return
                ended = true
                close()
                if (open) openTaskChat()
            }
            addView(Button(context).apply {
                text = context.getString(R.string.b50_close_private, privateCount)
                isAllCaps = false
                setOnClickListener { finish(false) }
            })
            addView(Button(context).apply {
                text = context.getString(R.string.b50_open_task_chat)
                isAllCaps = false
                setOnClickListener { finish(true) }
            })
        }

    fun finished(context: Context, files: List<DriveEndFile>, now: Long, openTaskChat: () -> Unit,
                 personalTabs: List<DriveGroupRow> = emptyList()): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            addView(TextView(context).apply { text = context.getString(R.string.b50_no_browser_access) })
            personalRows(context, personalTabs).forEach { addView(it) }
            files.forEach { file ->
                file.remaining(now)?.let { left -> addView(TextView(context).apply { text = "${file.name} · $left" }) }
            }
            addView(Button(context).apply {
                text = context.getString(R.string.b50_open_task_chat)
                isAllCaps = false
                setOnClickListener { openTaskChat() }
            })
        }
    private fun personalRows(context: Context, tabs: List<DriveGroupRow>): List<TextView> {
        if (tabs.isEmpty()) return emptyList()
        return listOf(TextView(context).apply { text = "Your Personal application stays open." }) +
            tabs.map { tab -> TextView(context).apply { text = "${tab.badge} · Stays open in Personal · No Drive control" } }
    }
}
