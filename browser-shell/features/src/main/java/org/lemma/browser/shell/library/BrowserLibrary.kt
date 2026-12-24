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
    private val navigation: LibraryNavigation? = null,
) : AutoCloseable {
    private var screen: LibraryScreen? = null
    private var clearSheet: android.app.Dialog? = null

    fun show(page: LibraryPage, fromHistory: Boolean = false) = show(page, fromHistory, savedFirst = false)

    fun show(page: LibraryPage, fromHistory: Boolean, savedFirst: Boolean) {
        if (page == LibraryPage.DELETE_BROWSING_DATA && showClearSheet(fromHistory)) return
        close()
        screen = when (page) {
            LibraryPage.BOOKMARKS -> BookmarksScreen(activity, history, openHere, openGroup, currentPage) {
                show(LibraryPage.READING_LIST)
            }
            LibraryPage.READING_LIST -> ReadingListScreen(activity, history, downloads, currentPage, openHere) {
                show(LibraryPage.BOOKMARKS)
            }.apply { preferCopies = savedFirst }
            LibraryPage.HISTORY -> HistoryScreen(activity, history, openHere, openTabs, openPrivate) {
                show(LibraryPage.DELETE_BROWSING_DATA, fromHistory = true)
            }.apply {
                this.openNewTab = this@BrowserLibrary.openNewTab
                switchLibrary = { target -> this@BrowserLibrary.show(target) }
            }
            LibraryPage.DOWNLOADS -> DownloadsScreen(activity, downloads, reader, regeneratePdf, downloadContext, navigationRules)
            LibraryPage.DELETE_BROWSING_DATA -> ClearBrowsingDataScreen(activity, clearData::clearData,
                if (fromHistory) ({ show(LibraryPage.HISTORY) }) else null)
        }.also { it.navigation(navigation); it.show() }
    }

    /** B47G: under v12 the delete-data page is a sheet over the current page; History stays beneath and refreshes. */
    private fun showClearSheet(fromHistory: Boolean): Boolean {
        clearSheet?.dismiss()
        var sheet: android.app.Dialog? = null
        val dismissed: () -> Unit = {
            if (clearSheet === sheet) {
                clearSheet = null
                if (fromHistory && screen is HistoryScreen) show(LibraryPage.HISTORY)
            }
        }
        sheet = if (org.lemma.browser.shell.chrome.v12DialogsOn(activity) &&
            org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity).lineLook) {
            createLineClearDataSheet(activity, history, clearData, dismissed)
        } else createB47ClearBrowsingDataSheet(activity, clearData::clearData, dismissed)
        if (sheet == null) return false
        if (!fromHistory) {
            screen?.dismiss()
            screen = null
        }
        clearSheet = sheet
        sheet.show()
        return true
    }

    fun readerChanged() { (screen as? DownloadsScreen)?.readerChanged() }

    override fun close() {
        val sheet = clearSheet
        clearSheet = null
        sheet?.dismiss()
        screen?.dismiss()
        screen = null
    }
}
