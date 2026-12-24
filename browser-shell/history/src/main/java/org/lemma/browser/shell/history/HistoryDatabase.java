// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(
    entities = {HistoryEntry.class, Bookmark.class, BookmarkFolder.class, ReadingListEntry.class,
            ReadingPosition.class, BlockedCount.class, SiteRequest.class, HiddenPart.class},
    version = 3
)
public abstract class HistoryDatabase extends RoomDatabase {
    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE bookmarks ADD COLUMN folderId TEXT NOT NULL DEFAULT 'mobile'");
            db.execSQL("ALTER TABLE bookmarks ADD COLUMN lastOpenedAt INTEGER");
            db.execSQL("ALTER TABLE bookmarks ADD COLUMN targetAddress TEXT");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_folderId ON bookmarks (folderId)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_targetAddress ON bookmarks (targetAddress)");
            db.execSQL("CREATE TABLE IF NOT EXISTS bookmark_folders (id TEXT NOT NULL, title TEXT NOT NULL, "
                    + "parentId TEXT, PRIMARY KEY(id))");
            db.execSQL("CREATE TABLE IF NOT EXISTS reading_list (address TEXT NOT NULL, title TEXT NOT NULL, "
                    + "savedAt INTEGER NOT NULL, readAt INTEGER, offlineCopyUri TEXT, PRIMARY KEY(address))");
        }
    };

    public static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS reading_progress ("
                    + "address TEXT NOT NULL, words INTEGER NOT NULL, "
                    + "percent INTEGER NOT NULL, firstAt INTEGER NOT NULL, "
                    + "lastAt INTEGER NOT NULL, scrolled INTEGER, "
                    + "PRIMARY KEY(address))");
            db.execSQL("CREATE TABLE IF NOT EXISTS kept_out ("
                    + "day INTEGER NOT NULL, kind TEXT NOT NULL, "
                    + "number INTEGER NOT NULL, "
                    + "PRIMARY KEY(day, kind))");
            db.execSQL("CREATE TABLE IF NOT EXISTS site_requests ("
                    + "site TEXT NOT NULL, permission TEXT NOT NULL, "
                    + "askedAt INTEGER NOT NULL, answer TEXT NOT NULL, "
                    + "lastUsedAt INTEGER, minutes INTEGER NOT NULL, "
                    + "PRIMARY KEY(site, permission, askedAt))");
            db.execSQL("CREATE TABLE IF NOT EXISTS hidden_parts ("
                    + "site TEXT NOT NULL, firstFolder TEXT NOT NULL, "
                    + "path TEXT NOT NULL, day INTEGER NOT NULL, "
                    + "PRIMARY KEY(site, firstFolder, path))");
        }
    };

    public abstract HistoryDao history();
}
