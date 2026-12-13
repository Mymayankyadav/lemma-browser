// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Activity;
import android.view.View;
import kotlin.Pair;
import kotlin.Unit;
import org.lemma.browser.shell.chrome.BrowserError;
import org.lemma.browser.shell.chrome.BrowserErrorsKt;
import org.lemma.browser.shell.chrome.BrowserFailure;
import org.lemma.browser.shell.chrome.BrowserNavigationRules;
import org.lemma.browser.shell.features.DownloadController;
import org.lemma.browser.shell.history.HistoryStore;
import org.lemma.browser.shell.library.BookmarksScreen;
import org.lemma.browser.shell.library.DownloadsScreen;
import org.lemma.browser.shell.library.ReadingListScreen;
import org.mozilla.geckoview.WebRequestError;

/** Bridge to the internal Kotlin views, like the existing B33 library fixture bridge. */
public final class B47LibraryFixtureBridge {
    private B47LibraryFixtureBridge() {}

    public static AutoCloseable showBookmarks(Activity activity, HistoryStore store, String address, String title) {
        BookmarksScreen screen = new BookmarksScreen(activity, store, ignored -> Unit.INSTANCE,
                (name, addresses) -> 0, () -> new Pair<>(address, title), null);
        screen.show();
        return screen::dismiss;
    }

    public static AutoCloseable showReadingList(Activity activity, HistoryStore store) {
        ReadingListScreen screen = new ReadingListScreen(activity, store, DownloadController.forContext(activity),
                () -> null, ignored -> Unit.INSTANCE, null);
        screen.show();
        return screen::dismiss;
    }

    public static AutoCloseable showDownloads(Activity activity) {
        DownloadsScreen screen = new DownloadsScreen(activity, DownloadController.forContext(activity),
                () -> null, (address, callback) -> Unit.INSTANCE, address -> null,
                (BrowserNavigationRules) address -> null);
        screen.show();
        return screen::dismiss;
    }

    public static View errorPage(Activity activity, String kind, boolean v12, Runnable action) {
        boolean crashed = "CRASHED".equals(kind);
        boolean timeout = "TIMEOUT".equals(kind);
        BrowserError type = crashed || timeout ? BrowserError.NETWORK : BrowserError.valueOf(kind);
        BrowserFailure failure = new BrowserFailure(type, "https://fixture.invalid/",
                timeout ? WebRequestError.ERROR_NET_TIMEOUT : null, null, crashed);
        return BrowserErrorsKt.browserErrorPage(activity, failure, v12, () -> {
            action.run();
            return Unit.INSTANCE;
        });
    }
}
