// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import android.content.Context
import android.content.SharedPreferences
import org.lemma.browser.shell.pagetools.PageToolPreferences
import android.os.Handler
import android.os.Looper
import androidx.room.Room
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.memory.BrowserMemoryRuntime
import org.lemma.browser.shell.memory.MemoryInbox
import org.lemma.browser.shell.settings.BrowserOrigin
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class HistorySuggestion(val address: String, val title: String, val bookmarked: Boolean)
data class LibraryHistoryPage(val entries: List<HistoryEntry>, val hasMore: Boolean)

/** The personal shell shares one writer queue, including across activity recreation. */
class HistoryStore private constructor(
    private val database: HistoryDatabase,
    private val appearance: SharedPreferences? = null,
    private val memories: (() -> MemoryInbox)? = null,
) {
    private val dao = database.history()
    private val ui = Handler(Looper.getMainLooper())

    init {
        // Older v3 installations may hold several answers for a single origin and permission.
        query({ removeSupersededRequests() }) { }
    }

    internal fun visit(address: String, title: String, failed: () -> Unit): String? {
        val safeAddress = historyAddress(address) ?: return null
        val entry = HistoryEntry(UUID.randomUUID().toString(), safeAddress, title.take(512), System.currentTimeMillis())
        transaction({
            visit(entry)
            markBookmarksOpenedForAddress(entry.address, entry.visitedAt)
        }) { if (it.isFailure) failed() }
        return entry.id
    }

    /** Holds no article text. A deletion wins even if a page remains open when its history is cleared. */
    internal fun writeReading(
        address: String, words: Int, percent: Int, first: Long, last: Long, visit: String, scrolled: Boolean? = null,
    ) {
        val safe = historyAddress(address) ?: return
        if (words <= 0 || percent !in 0..100 || last < first) return
        transaction({
            if (hasReadingVisit(visit, safe)) {
                val previous = readingPosition(safe)
                writePosition(ReadingPosition(safe, words, maxOf(percent, previous?.percent ?: 0),
                    minOf(first, previous?.firstAt ?: first), maxOf(last, previous?.lastAt ?: last),
                    mergedScroll(previous, scrolled)))
            }
        }) { }
    }

    internal fun recordRequest(request: SiteRequest) {
        query({ writeRequest(request) }) { }
    }

    /** A delayed capture-stop event can only update an existing grant. */
    internal fun usedPermission(request: SiteRequest, whenUsed: Long, minutes: Int) {
        query({ reportUse(request.site, request.permission, request.askedAt, whenUsed, minutes) }) { }
    }

    internal fun rememberBlocked(changes: List<BlockedCount>) {
        if (changes.isEmpty()) return
        transaction({
            for (entry in changes) {
                addCounter(BlockedCount(entry.day, entry.kind, 0))
                markBlocked(entry.day, entry.kind, entry.number)
            }
        }) { }
    }

    internal fun title(visitId: String, title: String) = query({ updateTitle(visitId, title.take(512)) }) { }

    internal fun <T> query(operation: HistoryDao.() -> T, finished: (Result<T>) -> Unit) {
        disk.execute {
            val result = try {
                Result.success(dao.operation())
            } catch (error: Exception) {
                Result.failure(error)
            }
            ui.post { finished(result) }
        }
    }

    private fun <T> transaction(operation: HistoryDao.() -> T, finished: (Result<T>) -> Unit) =
        query({ database.runInTransaction(Callable { operation(this) }) }, finished)

    /** The on-device job uses the same serialized reader as the shell. */
    fun recent(since: Long, limit: Int, finished: (Result<List<HistoryEntry>>) -> Unit) =
        query({ recent(since, limit) }, finished)

    fun historyEntries(text: String, finished: (Result<List<HistoryEntry>>) -> Unit) =
        historyPage(text, 0) { finished(it.map { page -> page.entries }) }

    fun historyTopics(text: String, finished: (Result<List<HistoryTopic>>) -> Unit) =
        historyPage(text, 0) { finished(it.map { page -> groupHistoryByTopic(page.entries) }) }

    fun historyPage(text: String, offset: Int, finished: (Result<LibraryHistoryPage>) -> Unit) =
        query({
            val rows = libraryHistoryPage(text.trim(), HISTORY_PAGE_SIZE + 1, offset.coerceAtLeast(0))
            LibraryHistoryPage(rows.take(HISTORY_PAGE_SIZE), rows.size > HISTORY_PAGE_SIZE)
        }, finished)

    /** Both ends of the time range are included. */
    fun historyInRange(since: Long, until: Long, finished: (Result<List<HistoryEntry>>) -> Unit) =
        query({ historyInRange(since, until) }, finished)

    fun clearHistory(since: Long, until: Long, finished: (Result<Int>) -> Unit) =
        transaction({
            HistoryPrivacy.delete {
                memories?.invoke()?.clearSourceHistory(since, until)
                erasePositions(since, until)
                val all = since == Long.MIN_VALUE && until == Long.MAX_VALUE
                val affected = if (all) emptyList() else visitedAddressesInRange(since, until)
                if (all) eraseRequests() else eraseRequestsInRange(since, until)
                val count = deleteHistoryInRange(since, until)
                if (all || count > 0) {
                    val clear = if (all) AppearanceClear.ALL else AppearanceClear.range(affected, visitedAddresses())
                    if (clear.everything) eraseAllParts() else clear.origins.forEach { revealPartsOnSite(it) }
                    appearance?.let { store ->
                        val keys = clear.styleKeys(store.all.keys)
                        if (keys.isNotEmpty()) {
                            val editor = store.edit()
                            keys.forEach { editor.remove(it) }
                            check(editor.commit())
                        }
                    }
                }
                count
            }
        }, finished)

    fun deleteVisits(ids: Collection<String>, finished: (Result<List<HistoryEntry>>) -> Unit) {
        val batches = LibrarySelection.batches(ids)
        transaction({
            if (batches.isEmpty()) emptyList() else HistoryPrivacy.delete {
                memories?.invoke()?.clearSourceVisits(batches.flatten().toSet())
                val deleted = batches.flatMap { batch ->
                    visitsById(batch).also { entries ->
                        if (entries.isNotEmpty()) erasePositionsFor(entries.map { it.address }.distinct())
                        deleteVisitsById(batch)
                    }
                }
                val removedSites = deleted.mapNotNullTo(mutableSetOf()) { BrowserOrigin.parse(it.address)?.value }
                if (removedSites.isNotEmpty()) {
                    for (address in visitedAddresses()) {
                        removedSites.remove(BrowserOrigin.parse(address)?.value)
                        if (removedSites.isEmpty()) break
                    }
                    removedSites.forEach(::eraseSiteRequests)
                }
                deleted
            }
        }, finished)
    }

    fun restoreVisits(entries: Collection<HistoryEntry>, finished: (Result<Unit>) -> Unit) {
        val snapshot = entries.toList()
        transaction({ restoreVisits(snapshot) }, finished)
    }

    fun bookmarkFolders(finished: (Result<List<BookmarkFolder>>) -> Unit) =
        query({ listOf(MOBILE_FOLDER) + bookmarkFolders() }, finished)

    fun bookmarks(folderId: String, search: String, sort: BookmarkSort, finished: (Result<List<Bookmark>>) -> Unit) =
        query({
            val text = search.trim()
            val rows = if (text.isEmpty()) bookmarksInFolder(folderId) else bookmarks(text, -1)
            sort.sorted(rows)
        }, finished)

    fun createBookmarkFolder(title: String, parentId: String, finished: (Result<BookmarkFolder>) -> Unit) =
        transaction({ insertFolder(parentId, title) }, finished)

    fun moveBookmarks(ids: Collection<String>, folderId: String, finished: (Result<Unit>) -> Unit) {
        val selection = ids.toList()
        query({ moveSelectedBookmarks(selection, folderId) }, finished)
    }

    fun deleteBookmarks(ids: Collection<String>, finished: (Result<List<Bookmark>>) -> Unit) {
        val batches = LibrarySelection.batches(ids)
        transaction({
            batches.flatMap { batch ->
                bookmarksById(batch).also { deleteBookmarksById(batch) }
            }
        }, finished)
    }

    fun restoreBookmarks(entries: Collection<Bookmark>, finished: (Result<Unit>) -> Unit) {
        val snapshot = entries.toList()
        transaction({ restoreBookmarks(snapshot) }, finished)
    }

    fun editBookmark(id: String, title: String, address: String, finished: (Result<Unit>) -> Unit) =
        query({ editBookmark(id, title.take(512), requireWebAddress(address)) }, finished)

    fun markBookmarkOpened(id: String, finished: (Result<Unit>) -> Unit) =
        query({ markBookmarkOpened(id, System.currentTimeMillis()) }, finished)

    fun isBookmarked(address: String, finished: (Result<Boolean>) -> Unit) =
        query({ historyAddress(address)?.let(::bookmarkByAddress) != null }, finished)

    fun toggleBookmark(address: String, title: String, finished: (Result<Boolean>) -> Unit) =
        transaction({
            val safeAddress = requireWebAddress(address)
            if (bookmarkByAddress(safeAddress) == null) {
                bookmark(newBookmark(safeAddress, title, System.currentTimeMillis(), BookmarkFolder.MOBILE_ID))
                true
            } else {
                removeBookmark(safeAddress)
                false
            }
        }, finished)

    internal fun applyBookmarkStar(
        address: String, title: String, displayedSaved: Boolean, finished: (Result<Bookmark?>) -> Unit,
    ) = query({
        val candidate = newBookmark(requireWebAddress(address), title, System.currentTimeMillis(), BookmarkFolder.MOBILE_ID)
        applyBookmarkStar(candidate, displayedSaved)
    }, finished)

    internal fun saveBookmark(address: String, title: String, finished: (Result<Unit>) -> Unit) =
        transaction({
            val safeAddress = requireWebAddress(address)
            val existing = bookmarkByAddress(safeAddress)
            if (existing == null) {
                bookmark(newBookmark(safeAddress, title, System.currentTimeMillis(), BookmarkFolder.MOBILE_ID))
            } else {
                bookmark(existing.savedAgain(title.take(512), safeAddress, System.currentTimeMillis()))
            }
        }, finished)

    /** The v12 form saves the chosen folder and the bookmark together, or neither on failure. */
    internal fun saveBookmarkInFolder(address: String, title: String, folderId: String, finished: (Result<Unit>) -> Unit) =
        transaction({
            requireFolder(folderId)
            val safeAddress = requireWebAddress(address)
            val existing = bookmarkByAddress(safeAddress)
            if (existing == null) {
                bookmark(newBookmark(safeAddress, title, System.currentTimeMillis(), folderId))
            } else {
                bookmark(existing.savedAgain(title.take(512), safeAddress, System.currentTimeMillis()))
                moveSelectedBookmarks(listOf(existing.id), folderId)
            }
        }, finished)

    internal fun editBookmarkInFolder(id: String, title: String, address: String, folderId: String, finished: (Result<Unit>) -> Unit) =
        transaction({
            requireFolder(folderId)
            editBookmark(id, title.take(512), requireWebAddress(address))
            moveSelectedBookmarks(listOf(id), folderId)
        }, finished)

    fun importBookmarks(input: () -> InputStream?, finished: (Result<Int>) -> Unit) =
        transaction({
            val now = System.currentTimeMillis()
            checkNotNull(input()) { "Could not open bookmarks file" }.bufferedReader(Charsets.UTF_8).use { reader ->
                NetscapeBookmarks.read(reader, ::historyAddress, object : NetscapeBookmarks.Receiver {
                    override fun folder(parentId: String, title: String): String =
                        if (title.isBlank()) parentId else insertFolder(parentId, title).id

                    override fun link(folderId: String, address: String, title: String, savedAt: Long?, openedAt: Long?) {
                        bookmark(newBookmark(address, title, savedAt ?: now, folderId, openedAt))
                    }
                })
            }
        }, finished)

    /** Parsing a shared file never writes a star or folder. */
    fun previewSharedBookmarks(name: String, input: () -> InputStream?, finished: (Result<SharedBookmarkFile>) -> Unit) =
        previewSharedBookmarks({ name }, input, finished)

    fun previewSharedBookmarks(name: () -> String, input: () -> InputStream?, finished: (Result<SharedBookmarkFile>) -> Unit) =
        query({ SharedBookmarks.preview(name(), checkNotNull(input()) { "Could not open bookmarks file" }) }, finished)

    /** Called only by the confirmed import action; this exact preview is applied in one transaction. */
    fun importSharedBookmarks(preview: SharedBookmarkFile, finished: (Result<SharedBookmarkUndo>) -> Unit) = transaction({
        val existing = bookmarkFolders().associateBy { it.parentId to it.title }.toMutableMap()
        val resolved = mutableMapOf(BookmarkFolder.MOBILE_ID to BookmarkFolder.MOBILE_ID)
        val addedFolders = mutableListOf<BookmarkFolder>()
        val addedStars = mutableListOf<Bookmark>()
        for (incoming in preview.folders) {
            val parent = resolved.getValue(incoming.parent)
            val key = parent to incoming.title
            val folder = existing.getOrPut(key) {
                insertFolder(parent, incoming.title).also(addedFolders::add)
            }
            resolved[incoming.id] = folder.id
        }
        val now = System.currentTimeMillis()
        for (incoming in preview.links) {
            if (bookmarkByAddress(incoming.address) == null) {
                val row = newBookmark(incoming.address, incoming.title, incoming.savedAt ?: now,
                    resolved.getValue(incoming.folder), incoming.openedAt)
                bookmark(row)
                addedStars.add(row)
            }
        }
        SharedBookmarkUndo(this@HistoryStore, addedStars.toList(), addedFolders.toList())
    }, finished)

    /** Compatibility for an existing explicit import caller. The shared-file entry uses preview first. */
    fun importSharedBookmarks(input: () -> InputStream?, finished: (Result<Int>) -> Unit) =
        previewSharedBookmarks("bookmarks", input) { preview ->
            preview.fold(onSuccess = { file -> importSharedBookmarks(file) { result -> finished(result.map { it.count }) } },
                onFailure = { finished(Result.failure(it)) })
        }

    fun undoSharedBookmarks(change: SharedBookmarkUndo, finished: (Result<Int>) -> Unit) = query({
        require(change.owner === this@HistoryStore) { "This import belongs to another library" }
        if (change.used) 0 else {
            val removed = database.runInTransaction(Callable {
                val count = change.stars.sumOf { star ->
                    removeImportedBookmark(star.id, star.title, star.savedAt, star.folderId, star.lastOpenedAt, star.targetAddress)
                }
                change.folders.asReversed().forEach { folder ->
                    removeEmptyImportedFolder(folder.id, folder.title, folder.parentId)
                }
                count
            })
            change.used = true
            removed
        }
    }, finished)

    fun exportBookmarks(output: () -> OutputStream?, finished: (Result<Unit>) -> Unit) =
        query({
            val snapshot = database.runInTransaction(Callable { bookmarkFolders() to bookmarks("", -1) })
            checkNotNull(output()) { "Could not create bookmarks file" }.bufferedWriter(Charsets.UTF_8).use { writer ->
                NetscapeBookmarks.write(writer, snapshot.first, snapshot.second)
            }
        }, finished)

    fun readingList(read: Boolean, search: String, finished: (Result<List<ReadingListEntry>>) -> Unit) =
        query({ readingList(read, search.trim()) }, finished)

    fun savedReadingCopies(finished: (Result<List<ReadingListEntry>>) -> Unit) =
        query({ savedReadingCopies() }, finished)

    /** Title/address pairs from one explicit Personal selection; existing rows stay unchanged. */
    fun addReadingListBatch(
        selected: List<Pair<String, String>>,
        finished: (Result<ReadingListUndo>) -> Unit,
    ) = transaction({
        val saved = System.currentTimeMillis()
        val added = selected.mapNotNull { (title, address) ->
            val safe = historyAddress(address.trim()) ?: return@mapNotNull null
            val entry = ReadingListEntry(safe, title.take(512), saved, null, null)
            entry.takeIf { addReadingListIfMissing(it) != -1L }
        }
        ReadingListUndo(this@HistoryStore, added.toList())
    }, finished)

    fun undoReadingListBatch(change: ReadingListUndo, finished: (Result<Int>) -> Unit) = query({
        require(change.owner === this@HistoryStore) { "This change belongs to another reading list" }
        if (change.used) 0 else {
            val removed = database.runInTransaction(Callable {
                change.added.sumOf { removeUnchangedReadingAddition(it.address, it.title, it.savedAt) }
            })
            // A failed transaction leaves the original owner action available for Undo.
            change.used = true
            removed
        }
    }, finished)

    fun addReadingList(address: String, title: String, finished: (Result<Unit>) -> Unit) =
        query({
            addReadingList(ReadingListEntry(requireWebAddress(address), title.take(512),
                System.currentTimeMillis(), null, null))
        }, finished)

    fun markReadingListRead(address: String, read: Boolean, finished: (Result<Unit>) -> Unit) =
        query({ markReadingListRead(requireWebAddress(address), if (read) System.currentTimeMillis() else null) }, finished)

    internal fun markShelfRead(address: String, read: Boolean, finished: (Result<Unit>) -> Unit) =
        transaction({
            val safe = requireWebAddress(address)
            markReadingListRead(safe, if (read) System.currentTimeMillis() else null)
            if (!read && (readingPosition(safe)?.percent ?: 0) >= 90) erasePositionsFor(listOf(safe))
        }, finished)

    fun setReadingListOfflineCopy(address: String, copyUri: String?, finished: (Result<Unit>) -> Unit) =
        query({
            require(copyUri == null || URI(copyUri).scheme in setOf("content", "file")) { "Choose a local copy" }
            setReadingListOfflineCopy(requireWebAddress(address), copyUri)
        }, finished)

    fun saveReadingListOfflineCopy(address: String, title: String, copyUri: String, finished: (Result<Unit>) -> Unit) =
        transaction({
            require(URI(copyUri).scheme == "content") { "Choose a local copy" }
            val safeAddress = requireWebAddress(address)
            addReadingList(ReadingListEntry(safeAddress, title.take(512), System.currentTimeMillis(), null, null))
            setReadingListOfflineCopy(safeAddress, copyUri)
        }, finished)

    fun removeReadingList(address: String, finished: (Result<Unit>) -> Unit) =
        query({ removeReadingList(requireWebAddress(address)) }, finished)

    companion object {
        const val HISTORY_PAGE_SIZE = 200
        private val disk = Executors.newSingleThreadExecutor()
        @Volatile private var instance: HistoryStore? = null

        /** A store backed by a caller-owned database. */
        fun fromDatabase(database: HistoryDatabase): HistoryStore = HistoryStore(database)

        fun fromDatabase(database: HistoryDatabase, pagePreferences: SharedPreferences): HistoryStore =
            HistoryStore(database, pagePreferences)

        fun personal(context: Context): HistoryStore = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                val path = File(app.noBackupFilesDir, "lemma-browsing.db").absolutePath
                val database = Room.databaseBuilder(app, HistoryDatabase::class.java, path)
                    .addMigrations(HistoryDatabase.MIGRATION_1_2, HistoryDatabase.MIGRATION_2_3).build()
                val preferences = app.getSharedPreferences(PageToolPreferences.FILE, Context.MODE_PRIVATE)
                HistoryStore(database, preferences) { BrowserMemoryRuntime.inbox(app) }.also { instance = it }
            }
        }
    }
}

private val MOBILE_FOLDER = BookmarkFolder(BookmarkFolder.MOBILE_ID, "Mobile bookmarks", null)

private fun HistoryDao.requireFolder(id: String) {
    require(id == BookmarkFolder.MOBILE_ID || bookmarkFolderExists(id)) { "Bookmark folder is unavailable" }
}

private fun HistoryDao.insertFolder(parentId: String, title: String): BookmarkFolder {
    requireFolder(parentId)
    val name = title.trim().take(512)
    require(name.isNotEmpty()) { "Name the bookmark folder" }
    return BookmarkFolder(UUID.randomUUID().toString(), name, parentId).also(::createBookmarkFolder)
}

private fun newBookmark(address: String, title: String, savedAt: Long, folderId: String, openedAt: Long? = null) =
    Bookmark(UUID.randomUUID().toString(), title.take(512), savedAt, folderId, openedAt, address)

fun groupHistoryByTopic(entries: List<HistoryEntry>): List<HistoryTopic> = HistoryTopic.group(entries)

internal fun historyAddress(address: String): String? = geckoWebAddress(address)?.toASCIIString()?.takeIf { it.length <= 8192 }

private fun requireWebAddress(address: String): String =
    requireNotNull(historyAddress(address.trim())) { "Use an HTTP or HTTPS address" }

internal fun suggestions(dao: HistoryDao, text: String, limit: Int): List<HistorySuggestion> {
    val bookmarks = dao.suggestBookmarks(text, limit).map { HistorySuggestion(it.address, it.title, true) }
    if (bookmarks.size >= limit) return bookmarks
    val visits = dao.suggest(text, limit).map { HistorySuggestion(it.address, it.title, false) }
    return (bookmarks + visits).distinctBy(HistorySuggestion::address).take(limit)
}
