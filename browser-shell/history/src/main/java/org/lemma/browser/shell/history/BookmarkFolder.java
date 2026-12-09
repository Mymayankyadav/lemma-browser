// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "bookmark_folders")
public final class BookmarkFolder {
    public static final String MOBILE_ID = "mobile";

    @PrimaryKey @NonNull public final String id;
    @NonNull public final String title;
    @Nullable public final String parentId;

    public BookmarkFolder(@NonNull String id, @NonNull String title, @Nullable String parentId) {
        this.id = id;
        this.title = title;
        this.parentId = parentId;
    }
}
