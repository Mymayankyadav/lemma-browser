// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R
import org.lemma.browser.approvals.look.*

object DriveEndSheet {
    // Retain the B50 trailing-lambda call shape; new Personal rows use the explicit overload.
    fun view(context: Context, privateCount: Int, close: () -> Unit,
             openTaskChat: () -> Unit): LinearLayout =
        view(context, privateCount, close, openTaskChat, emptyList())

    @JvmOverloads
    fun view(context: Context, privateCount: Int, close: () -> Unit, openTaskChat: () -> Unit,
             personalTabs: List<DriveGroupRow>, line: Boolean = false): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            if (line) {
            addView(context.lineWords(context.getText(R.string.b59_end_disclosure), LineTypes.section))
            addView(context.lineWords(context.getText(R.string.b50_end_pages), LineTypes.read))
            addView(context.lineWords(context.getText(R.string.b50_end_requests), LineTypes.read))
        } else addView(TextView(context).apply { text = context.getString(R.string.b50_end_disclosure) })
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
            if (line) lineStyle(this)
        }

    fun finished(context: Context, files: List<DriveEndFile>, now: Long, openTaskChat: () -> Unit): LinearLayout =
        finished(context, files, now, openTaskChat, emptyList())

    @JvmOverloads
    fun finished(context: Context, files: List<DriveEndFile>, now: Long, openTaskChat: () -> Unit,
                 personalTabs: List<DriveGroupRow>, task: String? = null, draft: (() -> Boolean)? = null): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            if (task != null) {
            addView(context.lineWords(task, LineTypes.sheet))
            val count = personalTabs.size
            val summary = listOfNotNull(
                count.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.b59_personal_tabs, it, it) },
                context.getString(R.string.b59_drive_ended),
            ).joinToString(" · ")
            addView(context.lineWords(summary, LineTypes.second, LineWords.quiet))
        }
        addView(TextView(context).apply { text = context.getString(R.string.b50_no_browser_access) })
            personalRows(context, personalTabs).forEach { addView(it) }
            if (task != null && files.any { it.remaining(now) != null }) {
            addView(context.lineWords(context.getText(R.string.b59_task_files), LineTypes.section))
        }
        files.forEach { file ->
                file.remaining(now)?.let { left -> addView(TextView(context).apply { text = "${file.name} · $left" }) }
            }
            addView(Button(context).apply {
                text = context.getString(R.string.b50_open_task_chat)
                isAllCaps = false
                setOnClickListener { openTaskChat() }
            })
            if (task != null && draft != null) addView(Button(context).apply {
                text = context.getText(R.string.line_drive_routine)
                isAllCaps = false
                setOnClickListener {
                    if (isEnabled) {
                        isEnabled = false
                        if (!draft()) text = context.getText(R.string.line_drive_routine_unavailable)
                    }
                }
            })
            if (task != null) lineStyle(this)
        }

    private fun lineStyle(panel: LinearLayout) = with(panel) {
        val side = context.lineDp(20)
        setPadding(side, side, side, side)
        setBackgroundColor(LineFill.sheet.of(context))
        for (i in 0 until childCount) {
            val child = getChildAt(i) as TextView
            if (child is Button) child.lineDriveControl(child.text.toString())
            else if (child.getTag(R.id.line_type) == null) child.lineAppearance(LineTypes.read)
            child.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.lineDp(10) }
        }
    }

    private fun personalRows(context: Context, tabs: List<DriveGroupRow>): List<TextView> {
        if (tabs.isEmpty()) return emptyList()
        return listOf(TextView(context).apply { text = context.getString(R.string.b50_end_personal) }) +
            tabs.map { tab -> TextView(context).apply { text = "${tab.badge} · Stays open in Personal · No Drive control" } }
    }
}
