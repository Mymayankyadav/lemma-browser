// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.KeyguardManager
import android.net.Uri
import android.os.Looper
import android.view.View
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** Called by the host only for an owner-selected HTML document shared to the foreground Personal window. */
fun ManualTabView.openBookmarks(uri: Uri): Boolean {
    if (Looper.myLooper() != Looper.getMainLooper() || uri.scheme != "content" || uri.authority.isNullOrBlank()) return false
    fun visible() = BrowserChromePreferences(context).lineLook && canReceivePersonalTab() &&
        isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && hasWindowFocus() &&
        context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false
    if (!visible()) return false
    val resolver = context.contentResolver
    HistoryStore.personal(context).importSharedBookmarks({ resolver.openInputStream(uri) }) { result ->
        if (visible()) {
            note(result.fold({ count ->
                resources.getQuantityString(R.plurals.library_bookmarks_imported, count, count)
            }, { resources.getString(R.string.library_error) }))
        }
    }
    return true
}
