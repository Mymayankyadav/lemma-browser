// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.room.Entity;

@Entity(tableName = "kept_out", primaryKeys = {"day", "kind"})
public final class BlockedCount {
    public final long day;
    @NonNull public final String kind;
    public final long number;

    public BlockedCount(
            long day,
            @NonNull String kind,
            long number
    ) {
        this.day = day;
        this.kind = kind;
        this.number = number;
    }
}
