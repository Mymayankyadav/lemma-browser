// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import android.net.Uri
import android.text.format.Formatter
import android.widget.LinearLayout
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Chip
import org.lemma.browser.shell.features.DownloadCategory
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.features.openWarning
import org.mozilla.geckoview.GeckoSession
import java.io.InputStream
import java.text.NumberFormat

internal class DownloadsScreen(
    activity: Activity,
    private val downloads: DownloadController,
    private val reader: () -> ((Uri, String) -> Unit)?,
    private val regeneratePdf: (String, (Result<InputStream>) -> Unit) -> Unit,
    private val downloadContext: (String) -> GeckoSession?,
    private val navigationRules: BrowserNavigationRules,
) : LibraryListScreen(activity, R.string.library_downloads, R.string.library_downloads_search) {
    override val rowIcon: V12Icon get() = V12Icon.DOWNLOAD
    override val flatRows: Boolean get() = !v12 || !V12Sheet.wide(ui)
    override val inlineActions: Boolean get() = true

    private var allRecords = emptyList<DownloadRecord>()
    private var category = DownloadCategory.ALL
    private var subscription: AutoCloseable? = null
    private val filter = ui.libraryButton(ui.getString(R.string.library_download_all), ::chooseCategory)
    private val chips = mutableMapOf<DownloadCategory, android.widget.TextView>()
    private val percentage = NumberFormat.getPercentInstance()

    override fun shown() {
        if (line) display(emptyList(), R.string.library_loading)
        if (v12) {
            // B46 (v9-b13-downloads): one chip per category in a scrolling row; the chosen one is accent-soft.
            val row = LinearLayout(ui).apply { setPaddingRelative(ui.dp(12), ui.dp(4), ui.dp(12), 0) }
            DownloadCategory.entries.forEach { option ->
                val chip = android.widget.TextView(ui).apply {
                    text = ui.getString(option.label())
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { category = option; render(scrollToTop = true) }
                }
                chip.v12Chip(palette, option == category)
                chips[option] = chip
                row.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
            }
            controls.addView(android.widget.HorizontalScrollView(ui).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        } else controls.addView(filter)
        subscription = downloads.observe { records ->
            if (active) {
                allRecords = records
                render()
            }
        }
        downloads.requestNotifications(activity)
    }

    override fun closed() { subscription?.close(); subscription = null }

    override fun searchChanged() = render(scrollToTop = true)

    override fun topActions() = listOf(action(R.string.library_download_filter) { chooseCategory() })

    fun readerChanged() { if (active) render() }

    private fun chooseCategory() = showActions(DownloadCategory.entries.map { option ->
        LibraryAction(ui.getString(option.label()), checked = category == option) {
            category = option
            render(scrollToTop = true)
        }
    }, ui.getString(R.string.library_download_filter))

    private fun render(scrollToTop: Boolean = false) {
        val categoryLabel = ui.getString(category.label())
        filter.text = categoryLabel
        chips.forEach { (option, chip) ->
            chip.v12Chip(palette, option == category)
            chip.isSelected = option == category
            chip.minHeight = ui.dp(48)
            chip.minimumHeight = ui.dp(48)
            chip.minWidth = ui.dp(48)
            chip.minimumWidth = ui.dp(48)
        }
        filter.contentDescription = ui.getString(R.string.library_label_value, ui.getString(R.string.library_download_filter),
            categoryLabel)
        val search = query
        val rows = allRecords.asSequence()
            .filter { category == DownloadCategory.ALL || it.category == category }
            .filter { it.name.contains(search, ignoreCase = true) || it.sourceHost.contains(search, ignoreCase = true) }
            .map(::row).toList()
        display(rows, if (search.isEmpty()) R.string.library_downloads_empty else R.string.library_no_matches, scrollToTop)
    }

    private fun row(record: DownloadRecord): LibraryRow.Item {
        val host = record.sourceHost.ifBlank { ui.getString(R.string.library_unknown_source) }
        val transferred = Formatter.formatShortFileSize(ui, record.bytesDownloaded)
        val total = record.totalBytes?.takeIf { it > 0 }
        val size = if (total == null || record.state == DownloadState.COMPLETE) transferred else {
            ui.getString(R.string.library_download_size, transferred, Formatter.formatShortFileSize(ui, total))
        }
        val date = ui.getString(R.string.library_label_value, ui.libraryDate(record.createdAtMillis),
            ui.libraryTime(record.createdAtMillis))
        val details = ui.getString(R.string.library_item_details, size, host) + if (v12) " · $date" else "\n" + date
        val complete = record.state == DownloadState.COMPLETE
        val running = record.state == DownloadState.DOWNLOADING
        val paused = record.state == DownloadState.PAUSED
        val waiting = record.state == DownloadState.WAITING_WIFI
        val fraction = total?.let { (record.bytesDownloaded.toDouble() / it).coerceIn(0.0, 1.0) }
        val state = ui.getString(if (running && record.restarted) R.string.browser_download_restarted else record.state.label())
        val status = if (waiting && total != null) {
            ui.getString(R.string.line_download_waits_wifi_size, Formatter.formatShortFileSize(ui, total))
        } else if (fraction != null && (running || paused)) {
            ui.getString(R.string.library_item_details, state, percentage.format(fraction))
        } else state
        return LibraryRow.Item(
            title = record.name,
            details = details,
            state = if (v12 && complete) null else status,
            icon = if (!v12) null else when {
                record.state == DownloadState.FAILED -> V12Icon.HELP
                record.category == DownloadCategory.DOCUMENTS -> V12Icon.LIST
                record.category == DownloadCategory.IMAGES -> V12Icon.IMAGE
                record.category == DownloadCategory.VIDEO -> V12Icon.PLAY
                record.category == DownloadCategory.AUDIO -> V12Icon.LISTEN
                else -> V12Icon.DOWNLOAD
            },
            readerAction = if (v12 && complete && record.isPdf && record.risk == null && reader() != null)
                addToReader(record) else null,
            open = if (complete) ({ open(record, DownloadFileAction.OPEN) }) else null,
            actions = fileActions(record, complete, running, paused),
            quickActions = when {
                running -> if (record.canPause) listOf(pause(record), cancel(record)) else listOf(cancel(record))
                paused -> listOf(resume(record), cancel(record))
                waiting -> listOf(now(record), cancel(record))
                record.state == DownloadState.FAILED && record.canRetry -> listOf(retry(record))
                else -> emptyList()
            },
            showProgress = running || paused && fraction != null,
            progress = fraction?.let { (it * 100).toInt() },
        )
    }

    private fun fileActions(record: DownloadRecord, complete: Boolean, running: Boolean, paused: Boolean): List<LibraryAction> = buildList {
        val waiting = record.state == DownloadState.WAITING_WIFI
        if (complete) {
            add(action(R.string.library_open) { open(record, DownloadFileAction.OPEN) })
            add(action(R.string.library_open_with) { open(record, DownloadFileAction.OPEN_WITH) })
            add(action(R.string.share_page) { perform(record, DownloadFileAction.SHARE) })
            add(action(R.string.library_show_in_folder) { perform(record, DownloadFileAction.SHOW_IN_FOLDER) })
            if (record.isPdf && record.risk == null && reader() != null) {
                add(addToReader(record))
            }
            add(action(R.string.library_delete_file) { deleteFile(record) })
        }
        if (running && record.canPause) add(pause(record))
        if (paused) add(resume(record))
        if (waiting) add(now(record))
        if (running || paused || waiting) add(cancel(record))
        if (record.state == DownloadState.FAILED) add(retry(record))
        if (!running && !paused && !waiting) add(action(R.string.library_remove_download) { this@DownloadsScreen.remove(record) })
    }

    private fun addToReader(record: DownloadRecord) = action(R.string.library_add_to_reader) {
        reader()?.let { callback -> downloads.addToReader(record.id, callback) { if (!it) failed() } }
    }

    private fun pause(record: DownloadRecord) = action(R.string.library_pause) { downloads.pause(record.id) }
    private fun resume(record: DownloadRecord) = action(R.string.library_resume) { downloads.resume(record.id) }
    private fun now(record: DownloadRecord) = action(R.string.line_download_now) { downloads.now(record.id) }
    private fun cancel(record: DownloadRecord) = action(android.R.string.cancel) { downloads.cancel(record.id) }
    private fun retry(record: DownloadRecord) = action(
        if (record.canRetry) R.string.library_retry else R.string.library_retry_unavailable,
        record.canRetry,
    ) { downloads.retry(activity, record.id, regeneratePdf, downloadContext, navigationRules) }

    private fun open(record: DownloadRecord, action: DownloadFileAction) {
        val warning = record.openWarning(ui)
        if (warning == null) {
            perform(record, action)
            return
        }
        confirm(R.string.library_risky_file, warning, R.string.library_open_anyway) {
            perform(record, action, riskAccepted = true)
        }
    }

    private fun deleteFile(record: DownloadRecord) {
        confirm(R.string.library_delete_file,
            ui.getString(R.string.library_delete_file_confirmation, record.name), R.string.library_delete_file) {
            perform(record, DownloadFileAction.DELETE)
        }
    }

    private fun perform(record: DownloadRecord, action: DownloadFileAction, riskAccepted: Boolean = false) {
        downloads.perform(activity, record.id, action, riskAccepted) { success ->
            if (!success) showNotice(R.string.library_file_unavailable)
            else if (action == DownloadFileAction.DELETE) showNotice(R.string.library_file_deleted)
        }
    }

    private fun remove(record: DownloadRecord) {
        downloads.remove(record.id) { result ->
            if (active) result.onSuccess { removed ->
                if (removed.count > 0) showNotice(R.string.library_removed_download) {
                    downloads.restore(removed) { if (it.isFailure) failed() }
                }
            }.onFailure { failed() }
        }
    }

    private fun DownloadCategory.label(): Int = when (this) {
        DownloadCategory.ALL -> R.string.library_download_all
        DownloadCategory.DOCUMENTS -> R.string.library_download_documents
        DownloadCategory.IMAGES -> R.string.library_download_images
        DownloadCategory.VIDEO -> R.string.library_download_video
        DownloadCategory.AUDIO -> R.string.library_download_audio
        DownloadCategory.OTHER -> R.string.library_download_other
    }

    private fun DownloadState.label(): Int = when (this) {
        DownloadState.DOWNLOADING -> R.string.library_downloading
        DownloadState.PAUSED -> R.string.library_paused
        DownloadState.FAILED -> R.string.library_failed
        DownloadState.COMPLETE -> R.string.library_complete
        DownloadState.CANCELLED -> R.string.library_cancelled
        DownloadState.WAITING_WIFI -> R.string.line_download_waits_wifi
    }
}
