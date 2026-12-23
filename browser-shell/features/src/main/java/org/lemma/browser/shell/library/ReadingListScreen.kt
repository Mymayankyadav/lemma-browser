// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import org.lemma.browser.approvals.look.TutorNote
import org.lemma.browser.approvals.look.lineHost
import org.lemma.browser.shell.history.ReadingPosition
import org.lemma.browser.shell.history.minutesLeft
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.RadioButton
import android.widget.RadioGroup
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadingListEntry
import java.io.IOException
import java.util.concurrent.Executors

internal class ReadingListScreen(
    activity: Activity,
    private val store: HistoryStore,
    private val downloads: DownloadController,
    private val currentPage: () -> Pair<String, String>?,
    private val openPage: (String) -> Unit,
    private val allBookmarks: (() -> Unit)? = null,
) : LibraryListScreen(activity, R.string.library_reading_list, R.string.library_reading_search) {
    override val rowIcon: V12Icon get() = V12Icon.READING
    override val inlineSearch: Boolean get() = true

    private data class OfflineCopy(val uri: Uri, val mimeType: String)

    var preferCopies = false
    private var read = false
    private var request = 0
    private var files = emptyList<DownloadRecord>()
    private var observer: AutoCloseable? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val savedCount = ui.libraryText(14f, secondary = true)
    private val unreadFilter = filterButton(R.string.library_unread)
    private val readFilter = filterButton(R.string.library_read)
    private val filters = RadioGroup(ui).apply {
        orientation = RadioGroup.HORIZONTAL
        setPaddingRelative(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4))
        addView(unreadFilter, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(readFilter, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f))
        check(unreadFilter.id)
        setOnCheckedChangeListener { _, checkedId ->
            read = checkedId == readFilter.id
            load(scrollToTop = true)
        }
    }

    override fun shown() {
        if (v12) {
            val all = ui.libraryButton(ui.getString(R.string.library_all_bookmarks)) { allBookmarks?.invoke() }
            all.isEnabled = allBookmarks != null
            libraryHeader(savedCount, all)
            all.headerGlyph(V12Icon.ARROW_LEFT)
            unreadFilter.v12ChoiceChip(palette)
            readFilter.v12ChoiceChip(palette)
            (unreadFilter.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginEnd = ui.dp(8)
        }
        if (v12) belowSearch.addView(filters) else controls.addView(filters)
        files = downloadableCopies(downloads.records())
        observer = downloads.observe { records ->
            val copies = downloadableCopies(records)
            if (active && copies != files) {
                files = copies
                load()
            }
        }
        load(scrollToTop = true)
    }

    override fun resumed() = load()

    override fun closed() { observer?.close(); observer = null }

    override fun searchChanged() = load(scrollToTop = true)

    override fun topActions() = listOf(action(R.string.library_add_to_reading_list, currentPage() != null) {
        val (address, title) = currentPage() ?: return@action
        store.addReadingList(address, title) { result ->
            if (active) result.onSuccess {
                showNotice(R.string.library_added_to_reading_list)
                filters.check(unreadFilter.id)
                load()
            }.onFailure { failed() }
        }
    })

    private fun filterButton(label: Int) = RadioButton(ui).apply {
        id = View.generateViewId()
        minimumHeight = ui.dp(48)
        setText(label)
    }

    private fun load(scrollToTop: Boolean = false) {
        val revision = ++request
        if (v12 && !line) refreshCount(revision)
        if (scrollToTop) display(emptyList(), R.string.library_loading, scrollToTop = true)
        if (line) {
            store.query({ readingShelf() }) { answer ->
                if (!active || request != revision) return@query
                val shelf = answer.getOrNull() ?: return@query listFailed { load(scrollToTop = true) }
                val counts = mutableListOf(savedPages(shelf.unread.size))
                shelf.minutes?.let { total ->
                    counts += if (total == 1) ui.getString(R.string.line_one_minute)
                        else ui.getString(R.string.line_minutes_count, total)
                }
                savedCount.text = counts.joinToString(", ")
                readFilter.text = ui.getString(R.string.line_page_and_minutes, ui.getString(R.string.library_read),
                    ui.getString(R.string.line_read_this_month, shelf.thisMonth))
                val rows = (if (read) shelf.read else shelf.unread).filter {
                    it.title.contains(query, true) || it.address.contains(query, true)
                }
                bind(revision, rows, shelf, scrollToTop)
            }
            return
        }
        store.readingList(read, query) { result ->
            if (!active || request != revision) return@readingList
            bind(revision, result.getOrElse { failed(); emptyList() }, null, scrollToTop)
        }
    }

    private fun bind(revision: Int, entries: List<ReadingListEntry>, shelf: ReadingShelf?, scrollToTop: Boolean) {
        val candidates = files
        val resolver = activity.applicationContext.contentResolver
        disk.execute {
            fun readable(uri: Uri?): OfflineCopy? {
                if (uri?.scheme != "content") return null
                return try {
                    resolver.openFileDescriptor(uri, "r")?.use {
                        OfflineCopy(uri, resolver.getType(uri) ?: "application/pdf")
                    }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            val copies = entries.map { entry ->
                val linked = entry.offlineCopyUri?.let(Uri::parse)
                val saved = readable(linked) ?: candidates.asSequence()
                    .filter { it.matchesSource(entry.address) }
                    .mapNotNull { readable(downloads.fileUri(it)) }
                    .firstOrNull()
                entry to saved
            }
            uiHandler.post {
                if (!active || request != revision) return@post
                val empty = if (query.isNotEmpty()) R.string.library_no_matches
                else if (read) R.string.library_empty_read else R.string.library_empty_unread
                val ordered = if (line && preferCopies) copies.sortedByDescending { it.second != null } else copies
                val items = ordered.map { (entry, copy) -> row(entry, copy, shelf?.progress?.get(entry.address)) }
                display(items, empty, scrollToTop)
                if (line && !read && query.isBlank() && entries.isNotEmpty()) {
                    showMatches(revision, entries, items, empty)
                }
            }
        }
    }

    private fun showMatches(revision: Int, unread: List<ReadingListEntry>, rows: List<LibraryRow>, empty: Int) {
        val owner = activity.window.decorView.lineHost() ?: return
        val services = owner.services
        val next = services.nextStep ?: return
        val give = services.giveToTutor ?: return
        fun current() = active && request == revision && !read && query.isBlank() &&
            activity.window.decorView.lineHost() === owner && owner.services === services && owner.page?.isPrivate != true
        if (!current()) return
        next { step ->
            uiHandler.post {
                if (step == null || step.title.isBlank() || !current()) return@post
                val pages = stepPages(unread, step.words)
                if (pages.isEmpty()) return@post
                val pair = pages.size == 2
                val heading = if (pair) ui.getString(R.string.line_step_both) else step.title
                val text = if (pair) ui.getString(R.string.line_step_pair, step.title)
                    else pages.joinToString(", ") { it.title }
                val label = if (pair) R.string.line_read_both else R.string.line_give_tutor
                var sending = false
                val handOff = action(label) {
                    if (!sending && current()) {
                        sending = true
                        give(TutorNote(pages.map { it.title to it.address })) { undo ->
                            uiHandler.post {
                                if (current()) {
                                    if (undo != null) showNotice(R.string.line_tutor_done) { undo.undo() }
                                    else { sending = false; failed() }
                                }
                            }
                        }
                    }
                }
                display(rows + LibraryRow.Item(heading, text, icon = V12Icon.READING,
                    quickActions = listOf(handOff)), empty)
            }
        }
    }

    private fun refreshCount(revision: Int) {
        store.readingList(false, "") { unread ->
            if (active && request == revision) {
                unread.onSuccess { unreadEntries ->
                    store.readingList(true, "") { finished ->
                        if (active && request == revision) finished.onSuccess { readEntries ->
                            savedCount.text = savedPages(unreadEntries.size + readEntries.size)
                        }
                    }
                }
            }
        }
    }

    private fun row(entry: ReadingListEntry, copy: OfflineCopy?, position: ReadingPosition?): LibraryRow.Item {
        val mark = action(if (read) R.string.library_mark_unread else R.string.library_mark_read) {
            val changed: (Result<Unit>) -> Unit = { result ->
                if (active) result.onSuccess { load() }.onFailure { failed() }
            }
            if (line) store.markShelfRead(entry.address, !read, changed)
            else store.markReadingListRead(entry.address, entry.readAt == null, changed)
        }
        val openOriginal: () -> Unit = { dismiss(); openPage(entry.address) }
        val site = libraryHost(entry.address)
        val duration = if (!line || read || position == null) null else minutesLeft(position.words, position.percent)?.let {
            ui.getString(if (position.percent > 0) R.string.line_minutes_left else R.string.line_minutes_total, it)
        }
        return LibraryRow.Item(
            title = entry.title.ifBlank { entry.address },
            details = if (duration == null) site else ui.getString(R.string.line_page_and_minutes, site, duration),
            state = if (copy == null) null else ui.getString(R.string.library_available_offline),
            open = if (copy == null) openOriginal else ({ openOffline(copy) }),
            swipe = if (read) null else mark,
            actions = buildList {
                if (copy != null) add(action(R.string.library_open_offline) { openOffline(copy) })
                add(action(if (copy == null) R.string.library_open else R.string.library_open_original, run = openOriginal))
                add(mark)
                add(action(R.string.library_remove_reading) {
                    store.removeReadingList(entry.address) { result ->
                        if (active) result.onSuccess {
                            showNotice(R.string.library_removed_reading)
                            load()
                        }.onFailure { failed() }
                    }
                })
            },
        )
    }

    private fun openOffline(copy: OfflineCopy) {
        val viewer = Intent(Intent.ACTION_VIEW).setDataAndType(copy.uri, copy.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            activity.startActivity(viewer)
        } catch (_: ActivityNotFoundException) {
            showNotice(R.string.library_file_unavailable)
        } catch (_: SecurityException) {
            showNotice(R.string.library_file_unavailable)
            load()
        }
    }

    private fun downloadableCopies(records: List<DownloadRecord>): List<DownloadRecord> = records.filter {
        it.state == DownloadState.COMPLETE && it.risk == null &&
            (it.isPdf || it.mimeType == "text/html" || it.mimeType == "application/xhtml+xml")
    }

    private companion object { val disk = Executors.newSingleThreadExecutor() }
}
