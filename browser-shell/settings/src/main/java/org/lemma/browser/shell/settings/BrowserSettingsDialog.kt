// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.app.Activity
import android.app.Dialog
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import org.mozilla.geckoview.GeckoSession

/** Shared native Settings window for shells that own their Gecko session. */
internal fun openBrowserSettingsDialog(
    activity: Activity,
    preferences: BrowserPreferences,
    host: BrowserSettingsHost,
    getSession: () -> GeckoSession?,
    onDismiss: () -> Unit,
): Dialog {
    val dialog = Dialog(activity)
    val view = BrowserSettingsView(activity, preferences, host) { dialog.dismiss() }
    if (!host.privateMode && host.safeBrowsing == null) view.useSafeBrowsingStatus { result ->
        readSafeBrowsingStatus(activity, getSession(), result)
    }
    dialog.setContentView(view)
    dialog.setOnDismissListener { onDismiss() }
    if (host.privateMode) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    dialog.show()
    if (org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity).v12Look) {
        // B46: the v12 settings page is full-bleed, not the platform dialog's inset card.
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(
            org.lemma.browser.shell.chrome.V12Tokens.palette(activity).surface))
    }
    dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    return dialog
}
