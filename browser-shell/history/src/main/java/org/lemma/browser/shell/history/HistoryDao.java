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

    @Query("SELECT COUNT(*) FROM bookmarks")
    int countStars();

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

    /** Undo owns only rows that still exactly match what this import added. */
    @Query("DELETE FROM bookmarks WHERE address = :id AND title = :title AND savedAt = :savedAt "
            + "AND folderId = :folderId AND lastOpenedAt IS :openedAt AND targetAddress IS :target")
    int removeImportedBookmark(String id, String title, long savedAt, String folderId,
                               @Nullable Long openedAt, @Nullable String target);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void restoreBookmarks(List<Bookmark> entries);

    @Query("SELECT * FROM bookmark_folders ORDER BY title COLLATE NOCASE, id")
    List<BookmarkFolder> bookmarkFolders();

    @Query("SELECT EXISTS(SELECT 1 FROM bookmark_folders WHERE id = :id)")
    boolean bookmarkFolderExists(String id);

    @Query("DELETE FROM bookmark_folders WHERE id = :id AND title = :title AND parentId IS :parent "
            + "AND NOT EXISTS(SELECT 1 FROM bookmarks WHERE folderId = :id) "
            + "AND NOT EXISTS(SELECT 1 FROM bookmark_folders AS child WHERE child.parentId = :id)")
    int removeEmptyImportedFolder(String id, String title, @Nullable String parent);

    @Insert void createBookmarkFolder(BookmarkFolder folder);

    @Insert(onConflict = OnConflictStrategy.IGNORE) void addReadingList(ReadingListEntry entry);

    @Insert(onConflict = OnConflictStrategy.IGNORE) long addReadingListIfMissing(ReadingListEntry entry);

    @Query("DELETE FROM reading_list WHERE address = :address AND title = :title AND savedAt = :savedAt "
            + "AND readAt IS NULL AND offlineCopyUri IS NULL")
    int removeUnchangedReadingAddition(String address, String title, long savedAt);

    @Query("SELECT * FROM reading_list WHERE offlineCopyUri IS NOT NULL ORDER BY savedAt DESC, address")
    List<ReadingListEntry> savedReadingCopies();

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

    @Query("SELECT address, COUNT(*) AS visits, MAX(visitedAt) AS latestVisit " +
            "FROM history_visits WHERE visitedAt >= :start AND visitedAt < :endExclusive GROUP BY address")
    List<HistoryAddressVisits> visitsDuring(long start, long endExclusive);

    @Query("SELECT v.* FROM history_visits v LEFT JOIN reading_progress r ON v.address = r.address " +
            "LEFT JOIN reading_list l ON v.address = l.address " +
            "WHERE (r.percent IS NULL OR r.percent < 90) AND l.readAt IS NULL " +
            "ORDER BY v.visitedAt DESC, v.rowid DESC LIMIT 1")
    @Nullable HistoryEntry lastUnfinished();

    @Query("SELECT id FROM history_visits WHERE address = :address ORDER BY visitedAt DESC, rowid DESC LIMIT 1")
    @Nullable String visitForReading(String address);

    @Query("SELECT EXISTS(SELECT 1 FROM history_visits WHERE id = :id AND address = :address)")
    boolean hasReadingVisit(String id, String address);

    @Query("SELECT * FROM reading_progress WHERE address = :address")
    @Nullable ReadingPosition readingPosition(String address);

    @Query("SELECT * FROM reading_progress ORDER BY lastAt DESC")
    List<ReadingPosition> readingPositions();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void writePosition(ReadingPosition entry);

    @Query("DELETE FROM reading_progress WHERE firstAt <= :until AND lastAt >= :since")
    void erasePositions(long since, long until);

    @Query("DELETE FROM reading_progress WHERE address IN (:addresses)")
    void erasePositionsFor(List<String> addresses);

    @Query("SELECT * FROM kept_out WHERE day BETWEEN :first AND :last")
    List<BlockedCount> blockedCounts(long first, long last);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void addCounter(BlockedCount count);

    @Query("UPDATE kept_out SET number = number + :count WHERE day = :day AND kind = :kind")
    void markBlocked(long day, String kind, long count);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertRequest(SiteRequest request);

    @Query("DELETE FROM site_requests WHERE site = :site AND permission = :kind AND askedAt < " +
            "(SELECT MAX(askedAt) FROM site_requests WHERE site = :site AND permission = :kind)")
    void keepNewestRequest(String site, String kind);

    @Transaction
    default void writeRequest(SiteRequest request) {
        insertRequest(request);
        keepNewestRequest(request.site, request.permission);
    }

    @Query("DELETE FROM site_requests WHERE askedAt BETWEEN :since AND :until " +
            "OR lastUsedAt BETWEEN :since AND :until")
    void eraseRequestsInRange(long since, long until);

    @Query("DELETE FROM site_requests WHERE EXISTS (SELECT 1 FROM site_requests AS newer " +
            "WHERE newer.site = site_requests.site AND newer.permission = site_requests.permission " +
            "AND newer.askedAt > site_requests.askedAt)")
    void removeSupersededRequests();

    @Query("SELECT DISTINCT address FROM history_visits")
    List<String> visitedAddresses();

    @Query("UPDATE site_requests SET lastUsedAt = :whenUsed, minutes = :minutes " +
        "WHERE site = :site AND permission = :kind AND askedAt = :asked AND answer = 'ON'")
    void reportUse(String site, String kind, long asked, long whenUsed, int minutes);

    @Query("SELECT * FROM site_requests ORDER BY askedAt DESC")
    List<SiteRequest> recentRequests();

    @Query("DELETE FROM site_requests")
    void eraseRequests();

    @Query("DELETE FROM site_requests WHERE site = :site")
    void eraseSiteRequests(String site);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void writePart(HiddenPart entry);

    @Query("SELECT * FROM hidden_parts WHERE site = :site AND firstFolder = :folder")
    List<HiddenPart> hiddenParts(String site, String folder);

    @Query("DELETE FROM hidden_parts WHERE site = :site AND firstFolder = :folder AND path = :path")
    void revealPart(String site, String folder, String path);

    @Query("SELECT COUNT(*) FROM hidden_parts WHERE site = :site")
    int hiddenPartsOnSite(String site);

    @Query("DELETE FROM hidden_parts WHERE site = :site")
    int revealPartsOnSite(String site);

    @Query("DELETE FROM hidden_parts")
    void eraseAllParts();

    @Query("SELECT DISTINCT address FROM history_visits WHERE visitedAt BETWEEN :since AND :until")
    List<String> visitedAddressesInRange(long since, long until);
}
