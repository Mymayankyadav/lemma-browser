// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.room.Entity;

@Entity(tableName = "hidden_parts", primaryKeys = {"site", "firstFolder", "path"})
public final class HiddenPart {
    @NonNull public final String site;
    @NonNull public final String firstFolder;
    @NonNull public final String path;
    public final long day;

    public HiddenPart(
            @NonNull String site,
            @NonNull String firstFolder,
            @NonNull String path,
            long day
    ) {
        this.site = site;
        this.firstFolder = firstFolder;
        this.path = path;
        this.day = day;
    }
}
