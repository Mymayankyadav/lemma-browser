// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface HistoryDao {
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

    @Insert(onConflict = OnConflictStrategy.REPLACE) void bookmark(Bookmark bookmark);

    @Query("DELETE FROM bookmarks WHERE address = :address") void removeBookmark(String address);

    @Query("SELECT * FROM bookmarks WHERE instr(lower(address), lower(:text)) > 0 "
            + "OR instr(lower(title), lower(:text)) > 0 ORDER BY savedAt DESC, address LIMIT :limit")
    List<Bookmark> bookmarks(String text, int limit);
}
