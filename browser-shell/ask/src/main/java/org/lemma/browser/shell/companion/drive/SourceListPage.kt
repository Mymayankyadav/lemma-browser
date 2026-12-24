// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.DownloadFiles
import org.lemma.browser.shell.pagetools.ArticlePdf
import org.lemma.browser.shell.pagetools.PrintArticle
import org.lemma.browser.shell.pagetools.PrintOptions
import java.io.OutputStream
import java.util.UUID

internal object SourceListPage {
    fun show(page: TaskFilePage, supplied: List<DriveSourceLine>) {
        val lines = TaskFileInputs.sources(supplied)
        val context = page.context
        page.body.removeAllViews()
        if (lines.isEmpty()) {
            page.body.addView(context.lineWords(context.getText(R.string.line_task_files_empty), LineTypes.read))
            return
        }
        var opening = false
        var saving = false
        val state = context.lineWords(context.getText(R.string.line_task_files_download), LineTypes.second, LineWords.quiet)
        page.body.addView(content(context, lines, { action ->
            if (!opening && !saving && page.current()) {
                opening = true
                runCatching(action).onSuccess { page.dialog.dismissImmediately() }.onFailure { page.failed() }
            }
        }, { save ->
            if (!opening && !saving && page.current()) {
                saving = true
                save.isEnabled = false
                page.prepare({ runCatching { savePdf(page, lines) } }) { result ->
                    saving = false
                    save.isEnabled = result.isFailure
                    state.text = result.fold({ context.getString(R.string.line_task_files_saved, it.name) },
                        { context.getText(R.string.line_task_files_failed) })
                    state.announceForAccessibility(state.text)
                }
            }
        }))
        page.body.addView(state)
    }

    private fun source(context: Context, line: DriveSourceLine) =
        context.getString(R.string.line_task_files_source, line.file, line.page)

    fun content(context: Context, lines: List<DriveSourceLine>, open: (() -> Unit) -> Unit,
                save: (View) -> Unit): LinearLayout {
        val rows = lines.map { line ->
            val tap = line.openSource?.let { action -> { open(action) } }
            LineRows.row(context, line.text, source(context, line), onTap = tap)
        }
        return LineRows.list(context, rows).apply {
            if (lines.all { it.openSource != null }) {
                addView(context.lineWords(context.getText(R.string.line_task_files_source_tip), LineTypes.second, LineWords.quiet))
            }
            lateinit var button: View
            button = LineButtons.button(context, context.getText(R.string.line_task_files_pdf)) { save(button) }
            addView(button)
        }
    }

    /** No task mutation, picker or participant capability. An explicit owner action creates a local copy. */
    private fun savePdf(page: TaskFilePage, lines: List<DriveSourceLine>): DownloadFiles.Saved {
        val context = page.context.applicationContext
        page.requireOwner()
        val pending = DownloadFiles(context).create(UUID.randomUUID().toString(), "Sources.pdf", "application/pdf")
        try {
            pending.output().use { write(context, lines, it) }
            return pending.publish { page.requireOwner(); Runnable {} }
        } catch (failure: Throwable) {
            runCatching { pending.discard() }
            throw failure
        }
    }

    fun write(context: Context, lines: List<DriveSourceLine>, output: OutputStream) {
        val items = JSONArray()
        for (line in TaskFileInputs.sources(lines)) {
            items.put(JSONObject().put("words", line.text + "\n" + source(context, line)))
        }
        val article = checkNotNull(PrintArticle.read(JSONObject()
            .put("title", context.getString(R.string.line_task_files_sources))
            .put("items", items).put("links", JSONArray())))
        ArticlePdf(PrintOptions()).write(article, output)
    }
}
