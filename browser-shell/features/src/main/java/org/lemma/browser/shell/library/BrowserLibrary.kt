// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.app.Activity
import android.net.Uri
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.history.HistoryStore
import java.io.InputStream
import org.mozilla.geckoview.GeckoSession

enum class LibraryPage { BOOKMARKS, READING_LIST, HISTORY, DOWNLOADS, DELETE_BROWSING_DATA }

internal class BrowserLibrary(
    private val activity: Activity,
    private val history: HistoryStore,
    private val downloads: DownloadController,
    private val clearData: ClearBrowsingData,
    private val currentPage: () -> Pair<String, String>?,
    private val openHere: (String) -> Unit,
    private val openTabs: (List<String>) -> Int,
    private val openGroup: (String, List<String>) -> Int,
    private val openPrivate: (String) -> Unit,
    private val reader: () -> ((Uri, String) -> Unit)?,
    private val regeneratePdf: (String, (Result<InputStream>) -> Unit) -> Unit,
    private val downloadContext: (String) -> GeckoSession?,
    private val navigationRules: BrowserNavigationRules,
    private val openNewTab: (() -> Unit)? = null,
) : AutoCloseable {
    private var screen: LibraryScreen? = null

    fun show(page: LibraryPage, fromHistory: Boolean = false) {
        close()
        screen = when (page) {
            LibraryPage.BOOKMARKS -> BookmarksScreen(activity, history, openHere, openGroup, currentPage) {
                show(LibraryPage.READING_LIST)
            }
            LibraryPage.READING_LIST -> ReadingListScreen(activity, history, downloads, currentPage, openHere) {
                show(LibraryPage.BOOKMARKS)
            }
            LibraryPage.HISTORY -> HistoryScreen(activity, history, openHere, openTabs, openPrivate) {
                show(LibraryPage.DELETE_BROWSING_DATA, fromHistory = true)
            }.apply { this.openNewTab = this@BrowserLibrary.openNewTab }
            LibraryPage.DOWNLOADS -> DownloadsScreen(activity, downloads, reader, regeneratePdf, downloadContext, navigationRules)
            LibraryPage.DELETE_BROWSING_DATA -> ClearBrowsingDataScreen(activity, clearData::clearData,
                if (fromHistory) ({ show(LibraryPage.HISTORY) }) else null)
        }.also { it.show() }
    }

    fun readerChanged() { (screen as? DownloadsScreen)?.readerChanged() }

    override fun close() {
        screen?.dismiss()
        screen = null
    }
}
