// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs;

import androidx.annotation.Nullable;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface TabDao {
    @Nullable @Query("SELECT * FROM tab_snapshot WHERE singleton = 1") TabDatabase.Status status();
    @Query("SELECT * FROM open_tabs ORDER BY position") List<TabDatabase.OpenTab> tabs();
    @Query("SELECT * FROM tab_details") List<TabDatabase.Details> details();
    @Query("SELECT * FROM tab_groups ORDER BY position") List<TabDatabase.Group> groups();
    @Query("SELECT * FROM recently_closed_tabs ORDER BY position") List<TabDatabase.Recent> recent();

    @Insert(onConflict = OnConflictStrategy.REPLACE) void putStatus(TabDatabase.Status row);
    @Insert void putTabs(List<TabDatabase.OpenTab> rows);
    @Insert(onConflict = OnConflictStrategy.REPLACE) void putDetails(List<TabDatabase.Details> rows);
    @Insert void putGroups(List<TabDatabase.Group> rows);
    @Insert void putRecent(List<TabDatabase.Recent> rows);

    @Query("DELETE FROM open_tabs") void clearTabs();
    @Query("DELETE FROM tab_details WHERE id IN (:ids)") void removeDetails(List<String> ids);
    @Query("DELETE FROM tab_groups") void clearGroups();
    @Query("DELETE FROM recently_closed_tabs") void clearRecent();
}
