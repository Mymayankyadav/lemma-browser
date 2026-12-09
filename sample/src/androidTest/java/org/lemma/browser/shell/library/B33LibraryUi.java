// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library;

import android.app.Activity;
import org.lemma.browser.shell.history.HistoryStore;
import kotlin.Unit;

public final class B33LibraryUi {
    public static AutoCloseable showHistory(Activity activity, HistoryStore store, Runnable clear) {
        HistoryScreen screen = new HistoryScreen(activity, store, address -> Unit.INSTANCE,
                addresses -> 0, address -> Unit.INSTANCE, () -> { clear.run(); return Unit.INSTANCE; });
        screen.show();
        return screen::dismiss;
    }
}
