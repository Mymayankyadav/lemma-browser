// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public enum BookmarkSort {
    NEWEST, OLDEST, A_TO_Z, LAST_OPENED;

    List<Bookmark> sorted(List<Bookmark> rows) {
        Comparator<Bookmark> oldest = Comparator.comparingLong(bookmark -> bookmark.savedAt);
        Comparator<Bookmark> newest = oldest.reversed();
        Comparator<Bookmark> order = switch (this) {
            case NEWEST -> newest;
            case OLDEST -> oldest;
            case A_TO_Z -> Comparator.comparing(
                    (Bookmark bookmark) -> bookmark.title.trim().isEmpty() ? bookmark.address : bookmark.title,
                    String.CASE_INSENSITIVE_ORDER
            ).thenComparing(newest);
            case LAST_OPENED -> Comparator.comparing(
                    (Bookmark bookmark) -> bookmark.lastOpenedAt,
                    Comparator.nullsLast(Comparator.reverseOrder())
            ).thenComparing(newest);
        };
        List<Bookmark> sorted = new ArrayList<>(rows);
        sorted.sort(order.thenComparing(bookmark -> bookmark.id));
        return sorted;
    }
}
