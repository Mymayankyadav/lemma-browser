// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import org.lemma.browser.shell.newtab.BookmarkPlace
import org.lemma.browser.shell.newtab.NewTabPreferences
import org.lemma.browser.shell.newtab.NewTabShortcutMode
import org.lemma.browser.core.R as Signs
import org.lemma.browser.approvals.look.*
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.addressFromInput
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.BookmarkFolder
import org.lemma.browser.shell.history.BookmarkSort
import org.lemma.browser.shell.history.HistoryStore

internal class BookmarksScreen(
    activity: Activity,
    private val store: HistoryStore,
    private val openPage: (String) -> Unit,
    private val openTabsInGroup: (String, List<String>) -> Int,
    private val currentPage: () -> Pair<String, String>? = { null },
    private val openReadingList: (() -> Unit)? = null,
) : LibraryListScreen(activity, R.string.history_bookmarks, R.string.history_search_bookmarks) {
    override val rowIcon: V12Icon get() = V12Icon.BOOKMARK
    override val inlineSearch: Boolean get() = true

    private var request = 0
    private var folderId = BookmarkFolder.MOBILE_ID
    private var folders = emptyList<BookmarkFolder>()
    private var bookmarks = emptyList<Bookmark>()
    private var sort = BookmarkSort.NEWEST
    private var selecting = false
    private val selected = linkedSetOf<String>()
    private val headerCount = ui.libraryText(14f, secondary = true)
    private var headerButton: android.widget.Button? = null
    private var folderCounts = emptyMap<String, Int>()
    private var readingCount: Int? = null
    private var countRequest = 0
    private var preparing = emptyList<ReadySet>()
    private var preparingFor: LineServices? = null
    private var setsRequest = 0

    private fun loadSets() {
        val generation = ++setsRequest
        val owner = activity.window.decorView.lineHost() ?: return
        val services = owner.services
        val sets = services.sets ?: return
        if (services.openSet == null || owner.page?.isPrivate == true) return
        sets { rows ->
            activity.runOnUiThread {
                if (active && generation == setsRequest && activity.window.decorView.lineHost() === owner &&
                    owner.services === services && owner.page?.isPrivate != true) {
                    preparingFor = services
                    preparing = rows.asSequence().filter { it.id.isNotBlank() && it.title.isNotBlank() &&
                        it.pages >= 0 && it.ready in 0..it.pages }.distinctBy { it.id }.take(3).toList()
                    render()
                }
            }
        }
    }

    override fun shown() {
        if (line) lineShortcut(R.string.library_new_folder, Signs.drawable.line_icon_folder) { createFolder(folderId) }
        if (v12) {
            val button = ui.libraryButton(ui.getString(R.string.library_save_current_page)) {
                if (folderId == BookmarkFolder.MOBILE_ID) saveCurrentPage()
                else enterFolder(BookmarkFolder.MOBILE_ID)
            }
            headerButton = button
            libraryHeader(headerCount, button)
            updateHeader()
        }
        display(emptyList(), R.string.library_loading)
        loadFolders { loadBookmarks() }
        if (line) loadSets()
    }

    override fun searchChanged() {
        selected.clear()
        bookmarks = emptyList()
        display(emptyList(), R.string.library_loading, scrollToTop = true)
        loadBookmarks(scrollToTop = true)
    }

    override fun goUp(): Boolean {
        if (selecting) {
            selectMode(false)
            return true
        }
        val parent = folders.firstOrNull { it.id == folderId }?.parentId ?: return false
        enterFolder(parent)
        return true
    }

    override fun topActions(): List<LibraryAction> = if (selecting) {
        val selection = bookmarks.filter { it.id in selected }
        listOf(
            action(R.string.library_move, selection.isNotEmpty()) { chooseMoveFolder(selection.map { it.id }) },
            action(R.string.library_delete, selection.isNotEmpty()) { delete(selection.map { it.id }) },
            action(R.string.library_open_group, selection.isNotEmpty()) { openGroup(selection) },
            action(R.string.library_done_selecting) { selectMode(false) },
        )
    } else listOf(
        action(R.string.library_sort) { chooseSort() },
        action(R.string.library_select, bookmarks.isNotEmpty()) { selectMode(true) },
        action(R.string.library_new_folder) { createFolder(folderId) },
        action(R.string.library_import_bookmarks) { transferBookmarks(importing = true) },
        action(R.string.library_export_bookmarks) { transferBookmarks(importing = false) },
    )

    private fun saveCurrentPage() {
        val (address, title) = currentPage() ?: return
        if (v12) {
            bookmarkForm(null, title, address)
            return
        }
        store.saveBookmark(address, title) { result ->
            if (active) result.onSuccess { loadBookmarks() }.onFailure { failed() }
        }
    }

    private fun updateHeader() {
        if (!v12) return
        val root = folderId == BookmarkFolder.MOBILE_ID
        val button = headerButton ?: return
        button.setText(if (root) R.string.library_save_current_page else R.string.library_all_bookmarks)
        button.isEnabled = !root || currentPage() != null
        button.headerGlyph(if (root) V12Icon.PLUS else null)
        val pages = if (root && folders.isNotEmpty() && folderCounts.size == folders.size &&
            (openReadingList == null || readingCount != null)) folderCounts.values.sum()
            else if (!root) folderCounts[folderId] else null
        val saved = pages?.let { savedPages(it + if (root) readingCount.orZero() else 0) }.orEmpty()
        headerCount.text = if (root && saved.isNotEmpty()) {
            val count = folders.count { it.parentId == folderId } + if (openReadingList != null) 1 else 0
            val label = ui.resources.getQuantityString(R.plurals.library_folder_count, count, count)
            ui.getString(R.string.library_saved_counts, label, saved)
        } else saved
    }

    private fun Int?.orZero() = this ?: 0

    private fun refreshCounts() {
        if (!v12) return
        val revision = ++countRequest
        val ids = folders.map { it.id }
        val counts = mutableMapOf<String, Int>()
        var pending = ids.size + if (openReadingList != null) 1 else 0
        var listCount: Int? = null
        fun done() {
            if (!active || countRequest != revision) return
            if (--pending == 0) {
                folderCounts = counts.toMap()
                readingCount = listCount
                render()
            }
        }
        for (id in ids) store.bookmarks(id, "", BookmarkSort.NEWEST) { result ->
            if (active && countRequest == revision) {
                result.onSuccess { counts[id] = it.size }
                done()
            }
        }
        if (openReadingList != null) {
            store.readingList(false, "") { unread ->
                if (active && countRequest == revision) {
                    store.readingList(true, "") { read ->
                        if (active && countRequest == revision) {
                            val first = unread.getOrNull()
                            val second = read.getOrNull()
                            if (first != null && second != null) listCount = first.size + second.size
                            done()
                        }
                    }
                }
            }
        }
    }

    private fun enterFolder(id: String) {
        folderId = id
        bookmarks = emptyList()
        render(scrollToTop = true)
        loadBookmarks(scrollToTop = true)
    }

    private fun loadFolders(loaded: () -> Unit) {
        store.bookmarkFolders { result ->
            if (!active) return@bookmarkFolders
            if (line && result.isFailure) {
                listFailed { loadFolders(loaded) }
                return@bookmarkFolders
            }
            result.onSuccess { folders = it }.onFailure { failed() }
            loaded()
        }
    }

    private fun loadBookmarks(scrollToTop: Boolean = false) {
        val revision = ++request
        store.bookmarks(folderId, query, sort) { result ->
            if (!active || request != revision) return@bookmarks
            if (line && result.isFailure) {
                listFailed { loadBookmarks(scrollToTop = true) }
                return@bookmarks
            }
            result.onSuccess { bookmarks = it }.onFailure { failed() }
            render(scrollToTop)
            if (query.isEmpty()) refreshCounts()
        }
    }

    private fun render(scrollToTop: Boolean = false) {
        if (detailShowing) return
        val root = folderId == BookmarkFolder.MOBILE_ID
        val folderTitle = if (v12 && !root) folders.firstOrNull { it.id == folderId }?.let(::folderName) else null
        setSelectedCount(if (selecting) selected.size else null, folderTitle)
        updateHeader()
        val rows = buildList {
            if (query.isEmpty() && !selecting) {
                val folder = folders.firstOrNull { it.id == folderId }
                val children = folders.filter { it.parentId == folderId }
                if (!v12 && folder != null) add(LibraryRow.Heading(folderName(folder)))
                if (v12 && (children.isNotEmpty() || root && openReadingList != null))
                    add(LibraryRow.Heading(ui.getString(R.string.library_folders_heading)))
                for (child in children) {
                    add(LibraryRow.Item(
                        title = folderName(child),
                        details = if (v12) folderCounts[child.id]?.let(::savedPages) ?: ui.getString(R.string.library_folder_item)
                            else ui.getString(R.string.library_folder_item),
                        icon = if (v12) V12Icon.LAYERS else null,
                        open = { enterFolder(child.id) },
                        actions = listOf(
                            action(R.string.library_open_folder) { enterFolder(child.id) },
                            action(R.string.library_new_subfolder) { createFolder(child.id) },
                        ),
                    ))
                }
                if (v12 && root && openReadingList != null) add(LibraryRow.Item(
                    title = ui.getString(R.string.library_reading_list),
                    details = readingCount?.let(::savedPages).orEmpty(),
                    icon = V12Icon.READING,
                    open = openReadingList,
                ))
                if (line && root) {
                    val services = preparingFor
                    val openSet = services?.openSet
                    if (openSet != null && activity.window.decorView.lineHost()?.services === services) for (set in preparing) {
                        add(LibraryRow.Item(
                            title = ui.getText(R.string.line_sets_preparing),
                            details = ui.getString(R.string.line_set_ready, set.title, set.ready, set.pages),
                            icon = V12Icon.LAYERS,
                            open = {
                                val owner = activity.window.decorView.lineHost()
                                if (active && owner != null && owner.services === services && owner.page?.isPrivate != true &&
                                    set in preparing) {
                                    dismiss()
                                    openSet(set.id)
                                }
                            },
                        ))
                    }
                }
                if (v12 && root && bookmarks.isNotEmpty())
                    add(LibraryRow.Heading(ui.getString(R.string.library_recently_saved)))
            }
            bookmarks.mapTo(this, ::bookmarkRow)
        }
        val empty = if (query.isEmpty()) R.string.library_empty_bookmarks else R.string.library_no_matches
        val visible = if (rows.size == 1 && rows.first() is LibraryRow.Heading) {
            rows + LibraryRow.Message(ui.getString(empty))
        } else rows
        display(visible, empty, scrollToTop)
    }

    private fun bookmarkRow(row: Bookmark): LibraryRow.Item {
        val title = row.title.ifBlank { row.address }
        val host = libraryHost(row.address)
        val folder = folders.firstOrNull { it.id == row.folderId }
        val details = if (query.isNotEmpty() && folder != null) {
            ui.getString(R.string.library_item_details, host, folderName(folder))
        } else host
        return if (selecting) LibraryRow.Item(title, details, checked = row.id in selected, open = { tick(row.id) })
        else LibraryRow.Item(
            title = title,
            details = details,
            open = { open(row) },
            longPress = { selecting = true; tick(row.id) },
            editAction = if (line) action(R.string.line_star_edit) { edit(row) } else null,
            actions = listOf(
                action(R.string.library_open) { open(row) },
                action(R.string.library_edit) { edit(row) },
                action(R.string.library_move) { chooseMoveFolder(listOf(row.id)) },
                action(R.string.library_delete) { delete(listOf(row.id)) },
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

    private fun open(row: Bookmark) {
        store.markBookmarkOpened(row.id) { }
        dismiss()
        openPage(row.address)
    }

    private fun openGroup(rows: List<Bookmark>) {
        val name = folders.firstOrNull { it.id == folderId }?.let(::folderName)
            ?: ui.getString(R.string.history_bookmarks)
        val count = openTabsInGroup(name, rows.map { it.address })
        if (count == 0) {
            showNotice(R.string.library_tabs_full)
            return
        }
        rows.take(count).forEach { store.markBookmarkOpened(it.id) { } }
        dismiss()
    }

    private fun chooseSort() = showActions(BookmarkSort.values().map { option ->
        LibraryAction(ui.getString(option.label()), checked = sort == option) {
            sort = option
            loadBookmarks(scrollToTop = true)
        }
    }, ui.getString(R.string.library_sort))

    private fun delete(ids: List<String>) {
        store.deleteBookmarks(ids) { result ->
            if (!active) return@deleteBookmarks
            result.onSuccess { removed ->
                selecting = false
                selected.clear()
                loadBookmarks()
                if (removed.isNotEmpty()) {
                    val message = ui.resources.getQuantityString(R.plurals.library_bookmarks_deleted, removed.size, removed.size)
                    showNotice(message) {
                        store.restoreBookmarks(removed) {
                            if (active && it.isFailure) failed()
                            if (active) loadBookmarks()
                        }
                    }
                }
            }.onFailure { failed() }
        }
    }

    private fun edit(row: Bookmark) {
        if (v12) {
            bookmarkForm(row, row.title, row.address)
            return
        }
        showSheet(ui.getString(R.string.library_edit_bookmark)) { sheet ->
            val title = editField(R.string.library_bookmark_title, row.title)
            val address = editField(R.string.address_hint, row.address, uri = true)
            addView(title)
            addView(address)
            val save = ui.libraryButton(ui.getString(R.string.browser_save)) {
                val target = addressFromInput(address.text.toString())
                if (target == null || target.length > 8192) {
                    address.error = ui.getString(R.string.invalid_address)
                    address.requestFocus()
                    return@libraryButton
                }
                sheet.dismiss()
                store.editBookmark(row.id, title.text.toString(), target) { result ->
                    if (active && result.isFailure) failed()
                    if (active) loadBookmarks()
                }
            }
            addView(save.sheetButton(primary = true))
            addView(ui.libraryButton(ui.getString(android.R.string.cancel)) { sheet.dismiss() }.sheetButton(primary = false))
        }
    }

    private fun bookmarkForm(row: Bookmark?, originalTitle: String, originalAddress: String) {
        if (detailShowing) return
        val choices = folders.toMutableList()
        var chosen = row?.folderId ?: folderId
        var saving = false
        var formActive = true
        val placement = if (line && NewTabPreferences.shortcutMode(ui) != NewTabShortcutMode.HIDE)
            runCatching { BookmarkPlace(ui, originalAddress) }.getOrNull() else null
        var addPlace: View? = null
        val inset = ui.dp(if (V12Sheet.wide(ui)) 32 else 16)
        val title = EditText(ui).apply {
            setText(originalTitle)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            id = View.generateViewId()
        }
        val address = EditText(ui).apply {
            setText(originalAddress)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            id = View.generateViewId()
        }
        fun name(id: String): String = choices.firstOrNull { it.id == id }?.let(::folderName)
            ?: ui.getString(R.string.library_mobile_bookmarks)
        fun outline() = GradientDrawable().apply {
            setColor(palette.surface)
            setStroke(ui.dp(1), palette.muted)
            cornerRadius = ui.dp(8).toFloat()
        }
        val folder = ui.libraryButton(name(chosen)) {
            if (!saving) showActions(choices.map { choice ->
                LibraryAction(folderName(choice), checked = choice.id == chosen) {
                    chosen = choice.id
                    folderControlText?.invoke(name(chosen))
                }
            }, ui.getString(R.string.b47h_bookmark_folder))
        }.apply {
            if (line) libraryLook() else v12Button(palette, V12ButtonKind.OUTLINED)
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            val chevron = V12IconDrawable(ui, V12Icon.CHEVRON_DOWN, palette.text, ui.dp(18))
            chevron.setBounds(0, 0, chevron.intrinsicWidth, chevron.intrinsicHeight)
            setCompoundDrawablesRelative(null, null, chevron, null)
            isEnabled = choices.isNotEmpty()
            id = View.generateViewId()
        }
        folderControlText = { folder.text = it }
        lateinit var contents: LinearLayout
        val form = ScrollView(ui).apply {
            isFillViewport = true
            addView(LinearLayout(ui).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(inset, ui.dp(16), inset, ui.dp(24))
                if (!line) addView(ui.libraryText(14f, ui.getString(if (row == null) R.string.b47h_bookmark_save_instruction
                    else R.string.b47h_bookmark_edit_instruction)).apply { v12Text(palette.muted, 14f) })
                addView(LinearLayout(ui).apply {
                    orientation = LinearLayout.VERTICAL
                    contents = this
                    if (!line) setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
                    if (!line) background = ui.v12CardRow(palette, true, true)
                    if (!line) addView(ui.libraryText(22f, originalTitle.ifBlank { originalAddress }).apply {
                        if (line) lineAppearance(LineType(22f, 27f, 600, serif = true))
                        else {
                            v12Text(palette.text, 22f)
                            typeface = Typeface.SERIF
                        }
                    })
                    if (!line) addView(ui.libraryText(13f, ui.getString(R.string.library_item_details, libraryHost(originalAddress), name(chosen))).apply {
                        if (line) lineAppearance(LineTypes.second, LineWords.quiet) else v12Text(palette.muted, 13f)
                        setPadding(0, ui.dp(4), 0, ui.dp(10))
                    })
                    if (!line) addView(v12Hairline(ui, palette))
                    fun field(label: Int, view: View) {
                        addView(ui.libraryText(14f, ui.getString(label)).apply {
                            if (line) lineAppearance(LineTypes.row) else v12Text(palette.text, 14f, 600)
                            labelFor = view.id
                            setPadding(0, ui.dp(16), 0, ui.dp(6))
                        })
                        if (line && view is EditText) view.libraryInput() else if (view is EditText) {
                            view.background = outline()
                            view.v12Text(palette.text, 16f)
                            view.setPaddingRelative(ui.dp(12), 0, ui.dp(12), 0)
                        }
                        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, if (line) WRAP_CONTENT else ui.dp(48)))
                    }
                    field(if (line) R.string.line_list_name else R.string.b47h_bookmark_name, title)
                    field(R.string.b47h_bookmark_address, address)
                    field(if (line) R.string.line_star_folder else R.string.b47h_bookmark_folder, folder)
                    placement?.let { choice ->
                        val label = ui.getText(R.string.line_bookmark_first)
                        val toggle = LineButtons.toggle(ui, label, choice.selected) { on ->
                            if (formActive && !saving && !choice.full) choice.selected = on
                        }.apply { isEnabled = !choice.full }
                        addPlace = toggle
                        addView(LineRows.row(ui, label, if (choice.full) ui.getText(R.string.line_bookmark_full) else null,
                            end = toggle))
                    }
                    if (line) {
                        addView(LineButtons.button(ui, ui.getText(R.string.library_new_folder), LineButtons.Style.NOTE) {
                            if (!saving) createFolder(chosen) { added ->
                                if (formActive && detailShowing && !saving) {
                                    choices.add(added)
                                    chosen = added.id
                                    folder.text = folderName(added)
                                    folder.isEnabled = true
                                }
                            }
                        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ui.dp(8) })
                        if (row != null) addView(LineRows.row(ui, ui.getText(R.string.line_star_remove),
                            icon = Signs.drawable.line_icon_close, onTap = {
                                if (!saving) {
                                    closeDetail()
                                    delete(listOf(row.id))
                                }
                            }))
                    }
                    val save = ui.libraryButton(ui.getString(if (line) R.string.line_list_keep else if (row == null) R.string.b47h_bookmark_save_title
                        else R.string.b47h_bookmark_save_changes)) {}.apply { if (line) libraryLook(true) else v12Button(palette, V12ButtonKind.PRIMARY) }
                    val cancel = ui.libraryButton(ui.getString(android.R.string.cancel)) { closeDetail() }.apply {
                        if (line) libraryLook() else v12Button(palette, V12ButtonKind.QUIET)
                    }
                    save.setOnClickListener {
                        if (saving) return@setOnClickListener
                        val target = addressFromInput(address.text.toString())
                        if (target == null || target.length > 8192) {
                            address.error = ui.getString(R.string.invalid_address)
                            address.requestFocus()
                            return@setOnClickListener
                        }
                        saving = true
                        save.isEnabled = false
                        cancel.isEnabled = false
                        title.isEnabled = false
                        address.isEnabled = false
                        folder.isEnabled = false
                        addPlace?.isEnabled = false
                        val finalTitle = title.text.toString()
                        val completed: (Result<Unit>) -> Unit = { result ->
                            if (active && formActive && detailShowing) {
                                result.onSuccess {
                                    val placed = placement == null || runCatching { placement.save(finalTitle, target) }.getOrDefault(false)
                                    closeDetail()
                                    if (!placed) failed()
                                    loadBookmarks()
                                }.onFailure {
                                    addPlace?.isEnabled = placement?.full == false
                                    saving = false
                                    save.isEnabled = true
                                    cancel.isEnabled = true
                                    title.isEnabled = true
                                    address.isEnabled = true
                                    folder.isEnabled = choices.isNotEmpty()
                                    failed()
                                }
                            }
                        }
                        if (row == null) store.saveBookmarkInFolder(target, title.text.toString(), chosen, completed)
                        else store.editBookmarkInFolder(row.id, title.text.toString(), target, chosen, completed)
                    }
                    if (line) {
                        addView(save, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(12) })
                        fun transfer(label: Int, detail: Int, importing: Boolean) {
                            addView(LineRows.row(ui, ui.getText(label), ui.getText(detail), Signs.drawable.line_icon_folder,
                                onTap = {
                                    if (!saving) {
                                        closeDetail()
                                        transferBookmarks(importing)
                                    }
                                }))
                        }
                        transfer(R.string.line_star_bring, R.string.line_star_bring_detail, true)
                        transfer(R.string.line_star_export, R.string.line_star_export_detail, false)
                    } else addView(LinearLayout(ui).apply {
                        addView(save, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        addView(cancel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ui.dp(8) })
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(16) })
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(24) })
            })
        }
        if (line) {
            (contents.parent as LinearLayout).removeView(contents)
            showStarSheet(contents) {
                formActive = false
                folderControlText = null
                if (active) render()
            }
            return
        }
        showDetail(if (row == null) R.string.b47h_bookmark_save_title else R.string.library_edit_bookmark, form) {
            formActive = false
            folderControlText = null
            render()
        }
    }

    private var folderControlText: ((String) -> Unit)? = null

    private fun createFolder(parentId: String, created: ((BookmarkFolder) -> Unit)? = null) {
        showSheet(ui.getString(R.string.library_new_folder)) { sheet ->
            val name = editField(R.string.library_folder_name)
            addView(name)
            addView(ui.libraryButton(ui.getString(R.string.browser_save)) {
                val title = name.text.toString().trim()
                if (title.isEmpty()) {
                    name.error = ui.getString(R.string.library_required)
                    name.requestFocus()
                    return@libraryButton
                }
                sheet.dismiss()
                store.createBookmarkFolder(title, parentId) { result ->
                    if (active && result.isFailure) failed()
                    if (active) result.onSuccess { created?.invoke(it) }
                    if (active) loadFolders { if (v12) loadBookmarks() else render() }
                }
            }.sheetButton(primary = true))
            addView(ui.libraryButton(ui.getString(android.R.string.cancel)) { sheet.dismiss() }.sheetButton(primary = false))
        }
    }

    private fun chooseMoveFolder(ids: List<String>) {
        val byId = folders.associateBy { it.id }
        val choices = folders.map { folder ->
            val path = generateSequence(folder) { it.parentId?.let(byId::get) }.take(folders.size).toList().asReversed()
            LibraryAction(path.joinToString(" / ", transform = ::folderName)) {
                store.moveBookmarks(ids, folder.id) { result ->
                    if (!active) return@moveBookmarks
                    result.onSuccess {
                        selecting = false
                        selected.clear()
                        showNotice(R.string.library_bookmarks_moved)
                        loadBookmarks()
                    }.onFailure { failed() }
                }
            }
        }
        showActions(choices, ui.getString(R.string.library_move_to))
    }

    private fun transferBookmarks(importing: Boolean) {
        val picker = bookmarkDocumentPicker(importing)
        BrowserSystemActivity.pickDocument(activity, picker) { document ->
            if (document == null) return@pickDocument
            if (!active) {
                document.close()
                return@pickDocument
            }
            val resolver = activity.contentResolver
            if (importing) {
                store.importBookmarks({ resolver.openInputStream(document.uri) }) { result ->
                    document.close()
                    if (active) result.onSuccess { count ->
                        showNotice(ui.resources.getQuantityString(R.plurals.library_bookmarks_imported, count, count))
                        loadFolders { loadBookmarks() }
                    }.onFailure { failed() }
                }
            } else {
                store.exportBookmarks({ resolver.openOutputStream(document.uri, "wt") }) { result ->
                    document.close()
                    if (active) result.onSuccess { showNotice(R.string.library_bookmarks_exported) }.onFailure { failed() }
                }
            }
        }
    }

    private fun editField(label: Int, value: String = "", uri: Boolean = false) = EditText(ui).apply {
        setHint(label)
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or (if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        setSingleLine()
        minimumHeight = ui.dp(48)
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        sheetField()
    }

    private fun folderName(folder: BookmarkFolder): String =
        if (folder.id == BookmarkFolder.MOBILE_ID) ui.getString(R.string.library_mobile_bookmarks) else folder.title

    private fun BookmarkSort.label(): Int = when (this) {
        BookmarkSort.NEWEST -> R.string.library_newest
        BookmarkSort.OLDEST -> R.string.library_oldest
        BookmarkSort.A_TO_Z -> R.string.library_a_to_z
        BookmarkSort.LAST_OPENED -> R.string.library_last_opened
    }
}

internal fun bookmarkDocumentPicker(importing: Boolean): Intent =
    Intent(if (importing) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        type = if (importing) "*/*" else "text/html"
        if (!importing) putExtra(Intent.EXTRA_TITLE, "bookmarks.html")
    }
