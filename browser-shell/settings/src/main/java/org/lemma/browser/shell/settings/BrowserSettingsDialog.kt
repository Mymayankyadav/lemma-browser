// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.app.Activity
import android.app.Dialog
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowManager
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoSession

/** Shared native Settings window for shells that own their Gecko session. */
internal fun openBrowserSettingsDialog(
    activity: Activity,
    preferences: BrowserPreferences,
    host: BrowserSettingsHost,
    getSession: () -> GeckoSession?,
    onDismiss: () -> Unit,
): Dialog {
    val v12 = BrowserChromePreferences(activity).v12Look
    val dialog = Dialog(activity)
    if (v12) dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val view = BrowserSettingsView(activity, preferences, host) { dialog.dismiss() }
    if (!host.privateMode && host.safeBrowsing == null) view.useSafeBrowsingStatus { result ->
        readSafeBrowsingStatus(activity, getSession(), result)
    }
    dialog.setContentView(view)
    if (BrowserChromePreferences(activity).lineLook) dialog.setOnKeyListener { _, key, event ->
        key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && view.handleBack()
    }
    dialog.setOnDismissListener { onDismiss() }
    if (host.privateMode) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    dialog.show()
    if (v12) {
        // B46: the v12 settings page is full-bleed, not the platform dialog's inset card.
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(
            V12Tokens.palette(activity).page))
    }
    dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    return dialog
}
