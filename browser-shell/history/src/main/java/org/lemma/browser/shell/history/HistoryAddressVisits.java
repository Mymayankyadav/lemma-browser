// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;

public final class HistoryAddressVisits {
    @NonNull public final String address;
    public final long visits;
    public final long latestVisit;

    public HistoryAddressVisits(@NonNull String address, long visits, long latestVisit) {
        this.address = address;
        this.visits = visits;
        this.latestVisit = latestVisit;
    }
}
