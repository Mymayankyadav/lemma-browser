// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "reading_list")
public final class ReadingListEntry {
    @PrimaryKey @NonNull public final String address;
    @NonNull public final String title;
    public final long savedAt;
    @Nullable public final Long readAt;
    @Nullable public final String offlineCopyUri;

    public ReadingListEntry(
        @NonNull String address,
        @NonNull String title,
        long savedAt,
        @Nullable Long readAt,
        @Nullable String offlineCopyUri
    ) {
        this.address = address;
        this.title = title;
        this.savedAt = savedAt;
        this.readAt = readAt;
        this.offlineCopyUri = offlineCopyUri;
    }
}
