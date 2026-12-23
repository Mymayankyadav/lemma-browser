// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.Entity;

@Entity(tableName = "site_requests", primaryKeys = {"site", "permission", "askedAt"})
public final class SiteRequest {
    @NonNull public final String site;
    @NonNull public final String permission;
    public final long askedAt;
    @NonNull public final String answer;
    @Nullable public final Long lastUsedAt;
    public final int minutes;

    public SiteRequest(
            @NonNull String site,
            @NonNull String permission,
            long askedAt,
            @NonNull String answer,
            @Nullable Long lastUsedAt,
            int minutes
    ) {
        this.site = site;
        this.permission = permission;
        this.askedAt = askedAt;
        this.answer = answer;
        this.lastUsedAt = lastUsedAt;
        this.minutes = minutes;
    }
}
