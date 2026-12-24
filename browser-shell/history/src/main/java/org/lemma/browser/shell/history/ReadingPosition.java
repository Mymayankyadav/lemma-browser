// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.Entity;
import androidx.room.Ignore;

@Entity(tableName = "reading_progress", primaryKeys = {"address"})
public final class ReadingPosition {
    @NonNull public final String address;
    public final int words;
    public final int percent;
    public final long firstAt;
    public final long lastAt;
    /** Unknown is distinct from an observation of just the first screen. */
    @Nullable public final Boolean scrolled;

    @Ignore
    public ReadingPosition(
            @NonNull String address,
            int words,
            int percent,
            long firstAt,
            long lastAt
    ) {
        this(address, words, percent, firstAt, lastAt, null);
    }

    public ReadingPosition(
            @NonNull String address,
            int words,
            int percent,
            long firstAt,
            long lastAt,
            @Nullable Boolean scrolled
    ) {
        this.address = address;
        this.words = words;
        this.percent = percent;
        this.firstAt = firstAt;
        this.lastAt = lastAt;
        this.scrolled = scrolled;
    }
}
