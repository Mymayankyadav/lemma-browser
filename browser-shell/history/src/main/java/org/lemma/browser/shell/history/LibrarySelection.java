// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

final class LibrarySelection {
    // Older SQLite versions allow 999 bound parameters. Leave room for the destination folder.
    private static final int BATCH_SIZE = 900;

    private LibrarySelection() {}

    static List<List<String>> batches(Collection<String> selection) {
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(selection));
        List<List<String>> batches = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += BATCH_SIZE) {
            batches.add(ids.subList(start, Math.min(start + BATCH_SIZE, ids.size())));
        }
        return batches;
    }
}
