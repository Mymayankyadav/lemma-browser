// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "bookmarks", indices = {@Index("folderId"), @Index("targetAddress")})
public final class Bookmark {
    // Version 1 used the URL as the key. The column stays in place as a stable row ID.
    @PrimaryKey @ColumnInfo(name = "address") @NonNull public final String id;
    @NonNull public final String title;
    public final long savedAt;
    @ColumnInfo(defaultValue = "'mobile'") @NonNull public final String folderId;
    @Nullable public final Long lastOpenedAt;
    @Nullable public final String targetAddress;
    @Ignore @NonNull public final String address;

    @Ignore
    public Bookmark(@NonNull String address, @NonNull String title, long savedAt) {
        this(address, title, savedAt, BookmarkFolder.MOBILE_ID, null, null);
    }

    public Bookmark(
        @NonNull String id,
        @NonNull String title,
        long savedAt,
        @NonNull String folderId,
        @Nullable Long lastOpenedAt,
        @Nullable String targetAddress
    ) {
        this.id = id;
        this.title = title;
        this.savedAt = savedAt;
        this.folderId = folderId;
        this.lastOpenedAt = lastOpenedAt;
        this.targetAddress = targetAddress;
        this.address = targetAddress == null ? id : targetAddress;
    }

    public Bookmark savedAgain(String title, String address, long savedAt) {
        return new Bookmark(id, title, savedAt, folderId, lastOpenedAt, address);
    }
}
