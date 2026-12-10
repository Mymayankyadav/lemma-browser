// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.Nullable;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import java.util.List;

@Dao
public interface HistoryDao {
    String DELETE_HISTORY_RANGE = "DELETE FROM history_visits WHERE visitedAt BETWEEN :since AND :until";
    String LIBRARY_HISTORY_PAGE = "SELECT * FROM history_visits WHERE instr(lower(address), lower(:text)) > 0 "
            + "OR instr(lower(title), lower(:text)) > 0 ORDER BY visitedAt DESC, id LIMIT :limit OFFSET :offset";
    @Insert void visit(HistoryEntry entry);

    @Query("UPDATE history_visits SET title = :title WHERE id = :id")
    void updateTitle(String id, String title);

    @Query("SELECT * FROM history_visits WHERE instr(lower(address), lower(:text)) > 0 "
            + "OR instr(lower(title), lower(:text)) > 0 ORDER BY visitedAt DESC, rowid DESC LIMIT :limit")
    List<HistoryEntry> search(String text, int limit);

    @Query("SELECT * FROM history_visits WHERE visitedAt >= :since ORDER BY visitedAt DESC, rowid DESC LIMIT :limit")
    List<HistoryEntry> recent(long since, int limit);

    @Query("SELECT address, COUNT(*) AS visits, MAX(visitedAt) AS latestVisit "
            + "FROM history_visits GROUP BY address")
    List<HistoryAddressVisits> shortcutVisits();

    @Query("SELECT visit.* FROM history_visits AS visit WHERE visit.rowid = ("
            + "SELECT newest.rowid FROM history_visits AS newest WHERE newest.address = visit.address "
            + "AND (instr(lower(newest.address), lower(:text)) > 0 OR instr(lower(newest.title), lower(:text)) > 0) "
            + "ORDER BY newest.visitedAt DESC, newest.rowid DESC LIMIT 1) "
            + "ORDER BY visit.visitedAt DESC, visit.rowid DESC LIMIT :limit")
    List<HistoryEntry> suggest(String text, int limit);

    @Query("DELETE FROM history_visits") void clearHistory();

    @Query("SELECT * FROM history_visits WHERE visitedAt BETWEEN :since AND :until "
            + "ORDER BY visitedAt DESC, rowid DESC")
    List<HistoryEntry> historyInRange(long since, long until);

    @Query(DELETE_HISTORY_RANGE)
    int deleteHistoryInRange(long since, long until);

    @Query(LIBRARY_HISTORY_PAGE)
    List<HistoryEntry> libraryHistoryPage(String text, int limit, int offset);

    @Query("SELECT * FROM history_visits WHERE visitedAt <= :beforeAt "
            + "AND (visitedAt < :beforeAt OR id > :beforeId) "
            + "AND (instr(lower(address), lower(:text)) > 0 OR instr(lower(title), lower(:text)) > 0) "
            + "ORDER BY visitedAt DESC, id LIMIT :limit")
    List<HistoryEntry> libraryHistoryAfter(String text, int limit, long beforeAt, String beforeId);

    /** Keep the global grouping scan and visible-row hydration on the same database snapshot. */
    @Transaction
    default HistoryTopic.Page libraryHistoryTopicPage(String text, int limit, int offset) {
        return HistoryTopic.page(this, text, limit, offset);
    }

    @Query("SELECT * FROM history_visits WHERE id IN (:ids) ORDER BY visitedAt DESC, id")
    List<HistoryEntry> visitsById(List<String> ids);

    @Query("DELETE FROM history_visits WHERE id IN (:ids)")
    void deleteVisitsById(List<String> ids);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void restoreVisits(List<HistoryEntry> entries);

    @Insert(onConflict = OnConflictStrategy.REPLACE) void bookmark(Bookmark bookmark);

    @Query("DELETE FROM bookmarks WHERE targetAddress = :address "
            + "OR (targetAddress IS NULL AND address = :address)")
    void removeBookmark(String address);

    @Query("SELECT * FROM bookmarks WHERE instr(lower(coalesce(targetAddress, address)), lower(:text)) > 0 "
            + "OR instr(lower(title), lower(:text)) > 0 "
            + "ORDER BY savedAt DESC, coalesce(targetAddress, address), address LIMIT :limit")
    List<Bookmark> bookmarks(String text, int limit);

    @Query("SELECT bookmark.* FROM bookmarks AS bookmark WHERE bookmark.address = ("
            + "SELECT candidate.address FROM bookmarks AS candidate "
            + "WHERE (candidate.targetAddress = coalesce(bookmark.targetAddress, bookmark.address) "
            + "OR (candidate.targetAddress IS NULL AND candidate.address = coalesce(bookmark.targetAddress, bookmark.address))) "
            + "AND (instr(lower(coalesce(candidate.targetAddress, candidate.address)), lower(:text)) > 0 "
            + "OR instr(lower(candidate.title), lower(:text)) > 0) "
            + "ORDER BY candidate.savedAt DESC, candidate.address LIMIT 1) "
            + "ORDER BY bookmark.savedAt DESC, coalesce(bookmark.targetAddress, bookmark.address) LIMIT :limit")
    List<Bookmark> suggestBookmarks(String text, int limit);

    @Query("SELECT * FROM bookmarks WHERE folderId = :folderId")
    List<Bookmark> bookmarksInFolder(String folderId);

    @Query("SELECT * FROM bookmarks WHERE address IN (:ids)")
    List<Bookmark> bookmarksById(List<String> ids);

    @Query("SELECT * FROM bookmarks WHERE targetAddress = :address "
            + "OR (targetAddress IS NULL AND address = :address) ORDER BY savedAt DESC, bookmarks.address LIMIT 1")
    @Nullable Bookmark bookmarkByAddress(String address);

    /** Apply the star the menu displayed. A save returns the row its Edit action owns. */
    @Transaction
    @Nullable
    default Bookmark applyBookmarkStar(Bookmark candidate, boolean displayedSaved) {
        if (displayedSaved) {
            removeBookmark(candidate.address);
            return null;
        }
        Bookmark existing = bookmarkByAddress(candidate.address);
        if (existing != null) return existing;
        bookmark(candidate);
        return candidate;
    }

    @Query("UPDATE bookmarks SET folderId = :folderId WHERE address IN (:ids)")
    void moveBookmarks(List<String> ids, String folderId);

    @Transaction
    default void moveSelectedBookmarks(List<String> ids, String folderId) {
        if (!BookmarkFolder.MOBILE_ID.equals(folderId) && !bookmarkFolderExists(folderId)) {
            throw new IllegalArgumentException("Bookmark folder is unavailable");
        }
        for (List<String> batch : LibrarySelection.batches(ids)) moveBookmarks(batch, folderId);
    }

    @Query("UPDATE bookmarks SET title = :title, targetAddress = :targetAddress WHERE address = :id")
    void editBookmark(String id, String title, String targetAddress);

    @Query("UPDATE bookmarks SET title = :title WHERE address = :id")
    int updateBookmarkTitle(String id, String title);

    default boolean renameSavedBookmark(Bookmark saved, String title) {
        return updateBookmarkTitle(saved.id, title) != 0;
    }

    @Query("UPDATE bookmarks SET lastOpenedAt = :openedAt WHERE address = :id")
    void markBookmarkOpened(String id, long openedAt);

    @Query("UPDATE bookmarks SET lastOpenedAt = :openedAt WHERE targetAddress = :address "
            + "OR (targetAddress IS NULL AND address = :address)")
    void markBookmarksOpenedForAddress(String address, long openedAt);

    @Query("DELETE FROM bookmarks WHERE address IN (:ids)")
    void deleteBookmarksById(List<String> ids);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void restoreBookmarks(List<Bookmark> entries);

    @Query("SELECT * FROM bookmark_folders ORDER BY title COLLATE NOCASE, id")
    List<BookmarkFolder> bookmarkFolders();

    @Query("SELECT EXISTS(SELECT 1 FROM bookmark_folders WHERE id = :id)")
    boolean bookmarkFolderExists(String id);

    @Insert void createBookmarkFolder(BookmarkFolder folder);

    @Insert(onConflict = OnConflictStrategy.IGNORE) void addReadingList(ReadingListEntry entry);

    @Query("SELECT * FROM reading_list WHERE ((readAt IS NOT NULL) = :read) "
            + "AND (instr(lower(address), lower(:text)) > 0 OR instr(lower(title), lower(:text)) > 0) "
            + "ORDER BY savedAt DESC, address")
    List<ReadingListEntry> readingList(boolean read, String text);

    @Query("UPDATE reading_list SET readAt = :readAt WHERE address = :address")
    void markReadingListRead(String address, @Nullable Long readAt);

    @Query("UPDATE reading_list SET offlineCopyUri = :copyUri WHERE address = :address")
    void setReadingListOfflineCopy(String address, @Nullable String copyUri);

    @Query("DELETE FROM reading_list WHERE address = :address")
    void removeReadingList(String address);
}
