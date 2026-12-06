// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "bookmarks")
public final class Bookmark {
    @PrimaryKey @NonNull public final String address;
    @NonNull public final String title;
    public final long savedAt;

    public Bookmark(@NonNull String address, @NonNull String title, long savedAt) {
        this.address = address;
        this.title = title;
        this.savedAt = savedAt;
    }
}
