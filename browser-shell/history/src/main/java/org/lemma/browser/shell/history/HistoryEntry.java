// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "history_visits", indices = {@Index("address"), @Index("visitedAt")})
public final class HistoryEntry {
    @PrimaryKey @NonNull public final String id;
    @NonNull public final String address;
    @NonNull public final String title;
    public final long visitedAt;

    public HistoryEntry(@NonNull String id, @NonNull String address, @NonNull String title, long visitedAt) {
        this.id = id;
        this.address = address;
        this.title = title;
        this.visitedAt = visitedAt;
    }
}
