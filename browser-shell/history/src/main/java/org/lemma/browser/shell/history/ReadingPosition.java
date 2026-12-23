// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.room.Entity;

@Entity(tableName = "reading_progress", primaryKeys = {"address"})
public final class ReadingPosition {
    @NonNull public final String address;
    public final int words;
    public final int percent;
    public final long firstAt;
    public final long lastAt;

    public ReadingPosition(
            @NonNull String address,
            int words,
            int percent,
            long firstAt,
            long lastAt
    ) {
        this.address = address;
        this.words = words;
        this.percent = percent;
        this.firstAt = firstAt;
        this.lastAt = lastAt;
    }
}
