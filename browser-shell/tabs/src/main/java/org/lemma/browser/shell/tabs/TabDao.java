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

    @Nullable @Query("SELECT * FROM group_reading WHERE groupId=:id") TabDatabase.Reading reading(String id);
    @Query("SELECT * FROM group_reading_page WHERE groupId=:id ORDER BY readAt DESC, position")
    List<TabDatabase.Finding> readings(String id);
    @Insert(onConflict = OnConflictStrategy.REPLACE) void configure(TabDatabase.Reading row);
    @Insert void record(List<TabDatabase.Finding> rows);
    @Query("DELETE FROM group_reading_page WHERE groupId=:id AND readAt NOT IN "
            + "(SELECT DISTINCT readAt FROM group_reading_page WHERE groupId=:id ORDER BY readAt DESC LIMIT 26)")
    void trimReadings(String id);
    @Query("DELETE FROM group_reading WHERE groupId NOT IN (SELECT id FROM tab_groups)") void removeSchedules();
    @Query("DELETE FROM group_reading_page WHERE groupId NOT IN (SELECT id FROM tab_groups)") void removeFindings();
}
