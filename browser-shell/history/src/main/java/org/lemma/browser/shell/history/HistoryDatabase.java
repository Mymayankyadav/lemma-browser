// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.room.Database;
import androidx.room.RoomDatabase;

@Database(entities = {HistoryEntry.class, Bookmark.class}, version = 1)
public abstract class HistoryDatabase extends RoomDatabase {
    public abstract HistoryDao history();
}
