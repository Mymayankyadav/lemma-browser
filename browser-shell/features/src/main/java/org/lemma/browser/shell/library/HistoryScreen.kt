// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import org.lemma.browser.core.R as Signs
import org.lemma.browser.approvals.look.*
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.LinearLayout
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.groupHistoryByTopic
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class HistoryScreen(
    activity: Activity,
    private val store: HistoryStore,
    private val openPage: (String) -> Unit,
    private val openTabs: (List<String>) -> Int,
    private val openPrivate: (String) -> Unit,
    private val clearData: () -> Unit,
) : LibraryListScreen(activity, R.string.history_visits, R.string.history_search_visits) {
    override val rowIcon: V12Icon get() = V12Icon.GLOBE
    override val inlineSearch: Boolean get() = true
    var openNewTab: (() -> Unit)? = null

    private data class Section(val title: String, val rows: List<HistoryEntry>)

    private var request = 0
    private var topics = false
    private var selecting = false
    private var sections = emptyList<Section>()
    private val selected = linkedSetOf<String>()
    private var offset = 0
    private var hasMore = false
    private var clearing = false
    private var clearHistoryButton: android.widget.Button? = null
    private val pageLabel = ui.libraryText(14f, secondary = true)
    private val pagingRow = LinearLayout(ui)
    private val newer = ui.libraryButton(ui.getString(R.string.library_history_newer)) { turnPage(-1) }
    private val older = ui.libraryButton(ui.getString(R.string.library_history_older)) { turnPage(1) }

    var switchLibrary: ((LibraryPage) -> Unit)? = null

    override fun shown() {
        if (line) {
            pageLabel.lineAppearance(LineTypes.second, LineWords.quiet)
            newer.libraryLook()
            older.libraryLook()
            switchLibrary?.let { switch ->
                lineShortcut(R.string.line_list_stars, Signs.drawable.line_icon_star) { switch(LibraryPage.BOOKMARKS) }
                lineShortcut(R.string.line_list_files, Signs.drawable.line_icon_down2) { switch(LibraryPage.DOWNLOADS) }
            }
            lineShortcut(R.string.line_list_clear, Signs.drawable.line_icon_trash, clearData)
        } else if (v12) {
            pageLabel.v12Text(palette.muted, 13f)
            pageLabel.setPaddingRelative(ui.dp(16), ui.dp(8), ui.dp(16), 0)
            newer.v12Button(palette, V12ButtonKind.QUIET)
            older.v12Button(palette, V12ButtonKind.QUIET)
        }
        if (v12 && !line) {
            // B46: frame native-history: "Recent visits" with the outlined Clear history button at the end.
            controls.addView(LinearLayout(ui).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPaddingRelative(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(4))
                addView(ui.libraryText(14f, secondary = true).apply {
                    text = ui.getString(R.string.b47h_recent_visits)
                    v12Text(palette.muted, 14f)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ui.libraryButton(ui.getString(R.string.b47h_clear_history)) { confirmClearHistory() }.apply {
                    clearHistoryButton = this
                    v12Button(palette, V12ButtonKind.OUTLINED)
                    val icon = org.lemma.browser.shell.chrome.V12IconDrawable(ui, V12Icon.TRASH, palette.text, ui.dp(18))
                    icon.setBounds(0, 0, icon.intrinsicWidth, icon.intrinsicHeight)
                    setCompoundDrawablesRelative(icon, null, null, null)
                    compoundDrawablePadding = ui.dp(8)
                })
            })
        }
        val paging = if (v12) belowSearch else controls
        paging.addView(pageLabel)
        paging.addView(pagingRow.apply {
            addView(newer, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(older, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
        if (v12) updatePaging()
        load(scrollToTop = true)
    }

    /** This action only deletes Personal history. The existing More > Delete browsing data remains unchanged. */
    private fun confirmClearHistory() {
        if (clearing) return
        showSheet(ui.getString(R.string.b47h_clear_history_title)) { sheet ->
            setPaddingRelative(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16))
            addView(ui.libraryText(16f, ui.getString(R.string.b47h_all_visits)).apply {
                v12Text(palette.text, 16f, 600)
            })
            addView(ui.libraryText(14f, ui.getString(R.string.b47h_clear_history_detail)).apply {
                v12Text(palette.muted, 14f)
                setPadding(0, ui.dp(16), 0, ui.dp(16))
            })
            val confirm = ui.libraryButton(ui.getString(R.string.b47h_clear_personal_history)) {
                sheet.dismiss()
                if (clearing || !active) return@libraryButton
                clearing = true
                clearHistoryButton?.isEnabled = false
                store.clearHistory(Long.MIN_VALUE, Long.MAX_VALUE) { result ->
                    if (!active) return@clearHistory
                    clearing = false
                    clearHistoryButton?.isEnabled = true
                    result.onSuccess {
                        selected.clear()
                        selecting = false
                        offset = 0
                        showNotice(R.string.library_data_deleted)
                        load(scrollToTop = true)
                    }.onFailure { failed() }
                }
            }.apply {
                v12Button(palette.copy(accent = palette.danger, onAccent = palette.surface), V12ButtonKind.PRIMARY)
            }
            val cancel = ui.libraryButton(ui.getString(android.R.string.cancel)) { sheet.dismiss() }.apply {
                v12Button(palette, V12ButtonKind.QUIET)
            }
            addView(LinearLayout(ui).apply {
                orientation = if (V12Sheet.wide(ui)) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                if (orientation == LinearLayout.HORIZONTAL) {
                    addView(confirm, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(cancel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                } else {
                    addView(confirm, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(cancel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                }
            })
            // The history confirmation is centered on a tablet, unlike the ordinary library action sheets.
            if (V12Sheet.wide(ui)) sheet.window?.apply {
                setGravity(android.view.Gravity.CENTER)
                attributes = attributes.apply { y = 0 }
            }
        }
    }

    private fun updatePaging() {
        if (!v12) return
        val visible = if (offset > 0 || hasMore) android.view.View.VISIBLE else android.view.View.GONE
        pageLabel.visibility = visible
        pagingRow.visibility = visible
    }

    override fun searchChanged() {
        selected.clear()
        offset = 0
        load(scrollToTop = true)
    }

    private fun turnPage(direction: Int) {
        if (direction < 0 && offset == 0 || direction > 0 && !hasMore) return
        offset = (offset + direction * HistoryStore.HISTORY_PAGE_SIZE).coerceAtLeast(0)
        selecting = false
        selected.clear()
        load(scrollToTop = true)
    }

    override fun goUp(): Boolean {
        if (!selecting) return false
        selectMode(false)
        return true
    }

    override fun topActions(): List<LibraryAction> = if (selecting) {
        val selection = sections.flatMap { section -> section.rows.filter { it.id in selected } }
        listOf(
            action(R.string.library_delete, selection.isNotEmpty()) { delete(selection.map { it.id }) },
            action(R.string.library_open_new_tabs, selection.isNotEmpty()) { openNewTabs(selection.map { it.address }) },
            action(R.string.library_done_selecting) { selectMode(false) },
        )
    } else listOf(
        action(R.string.library_select, sections.isNotEmpty()) { selectMode(true) },
        action(if (topics) R.string.library_group_days else R.string.library_group_topics) {
            topics = !topics
            load(scrollToTop = true)
        },
        action(R.string.library_clear_data, run = clearData),
    ) + if (line) listOf(action(R.string.b47h_clear_history, run = ::confirmClearHistory)) else emptyList()

    private fun load(scrollToTop: Boolean = false) {
        val revision = ++request
        newer.isEnabled = false
        older.isEnabled = false
        if (scrollToTop) {
            sections = emptyList()
            display(emptyList(), R.string.library_loading, scrollToTop = true)
        }
        store.historyPage(query, offset) { result ->
            if (!active || request != revision) return@historyPage
            result.onSuccess { page ->
                hasMore = page.hasMore
                if (page.entries.isEmpty() && offset > 0) {
                    offset = (offset - HistoryStore.HISTORY_PAGE_SIZE).coerceAtLeast(0)
                    load(scrollToTop = true)
                    return@historyPage
                }
                sections = if (topics) {
                    groupHistoryByTopic(page.entries).map { topic ->
                        val label = topic.title ?: ui.getString(R.string.library_topic_other)
                        Section(ui.resources.getQuantityString(R.plurals.library_topic_count, topic.pageCount, label,
                            topic.pageCount), topic.entries)
                    }
                } else days(page.entries)
            }.onFailure {
                hasMore = false
                if (line) {
                    updatePaging()
                    listFailed(history = true) { load(scrollToTop = true) }
                    return@historyPage
                }
                failed()
            }
            newer.isEnabled = offset > 0
            older.isEnabled = hasMore
            updatePaging()
            render(scrollToTop)
        }
    }

    private fun days(entries: List<HistoryEntry>): List<Section> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        return entries.groupBy { Instant.ofEpochMilli(it.visitedAt).atZone(zone).toLocalDate() }.map { (date, rows) ->
            val label = when (date) {
                today -> ui.getString(R.string.library_today)
                today.minusDays(1) -> ui.getString(R.string.library_yesterday)
                else -> ui.libraryDate(rows.first().visitedAt)
            }
            Section(label, rows)
        }
    }

    private fun render(scrollToTop: Boolean = false) {
        setSelectedCount(if (selecting) selected.size else null)
        pageLabel.text = ui.getString(R.string.library_history_page, offset / HistoryStore.HISTORY_PAGE_SIZE + 1) +
            if (topics) " · ${ui.getString(R.string.library_history_page_topics)}" else ""
        val rows = buildList {
            sections.forEach { section ->
                add(LibraryRow.Heading(section.title))
                section.rows.mapTo(this, ::historyRow)
            }
            if (line && sections.isNotEmpty() && !selecting) {
                add(LibraryRow.Message(ui.getString(R.string.line_list_no_private)))
            }
        }
        display(rows, if (query.isEmpty()) R.string.library_history_empty else R.string.library_no_matches, scrollToTop,
            emptyAction = if (v12 && query.isEmpty()) openNewTab?.let { callback ->
                action(R.string.b47h_open_new_tab) { dismiss(); callback() }
            } else null)
    }

    private fun historyRow(row: HistoryEntry): LibraryRow.Item {
        val title = row.title.ifBlank { row.address }
        val time = if (topics) ui.getString(R.string.library_label_value, ui.libraryDate(row.visitedAt),
            ui.libraryTime(row.visitedAt)) else ui.libraryTime(row.visitedAt)
        val combined = ui.getString(R.string.library_item_details, libraryHost(row.address), time)
        if (selecting) return LibraryRow.Item(title, combined, checked = row.id in selected, open = { tick(row.id) })
        val details = if (v12) libraryHost(row.address) else combined
        val delete = action(R.string.library_delete) { delete(listOf(row.id)) }
        return LibraryRow.Item(
            title = title,
            details = details,
            trailingText = time.takeIf { v12 },
            open = { dismiss(); openPage(row.address) },
            longPress = { selecting = true; tick(row.id) },
            swipe = delete,
            actions = listOf(
                action(R.string.library_open_new_tab) { openNewTabs(listOf(row.address)) },
                action(R.string.library_open_private_tab, Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dismiss()
                    openPrivate(row.address)
                },
                action(R.string.library_copy_link) { copy(row.address) },
                delete,
            ),
        )
    }

    private fun tick(id: String) {
        if (!selected.add(id)) selected.remove(id)
        render()
    }

    private fun selectMode(enabled: Boolean) {
        selecting = enabled
        selected.clear()
        render()
    }

    private fun openNewTabs(addresses: List<String>) {
        if (openTabs(addresses) == 0) showNotice(R.string.library_tabs_full) else dismiss()
    }

    private fun copy(address: String) {
        val clipboard = ui.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            failed()
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(ui.getString(R.string.library_copy_link), address))
        showNotice(R.string.library_link_copied)
    }

    private fun delete(ids: List<String>) {
        store.deleteVisits(ids) { result ->
            if (!active) return@deleteVisits
            result.onSuccess { removed ->
                selected.clear()
                selecting = false
                load()
                if (removed.isNotEmpty()) {
                    val message = ui.resources.getQuantityString(R.plurals.library_visits_deleted, removed.size, removed.size)
                    showNotice(message) {
                        store.restoreVisits(removed) {
                            if (active && it.isFailure) failed()
                            if (active) load()
                        }
                    }
                }
            }.onFailure { failed() }
        }
    }
}
