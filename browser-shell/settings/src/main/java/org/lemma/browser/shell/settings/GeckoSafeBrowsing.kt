// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.content.Context
import org.lemma.browser.shell.R
import org.lemma.browser.shell.siteinfo.GeckoSiteData
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.LemmaSessionRuntime

/** UI-thread diagnostic for the current Personal session. Provider URLs and keys stay in Gecko. */
fun readSafeBrowsingStatus(context: Context, session: GeckoSession?, result: (SafeBrowsingStatus) -> Unit) {
    val runtime = session?.takeIf { it.isOpen && !it.settings.usePrivateMode }?.let(LemmaSessionRuntime::forSession)
    if (runtime == null) {
        result(SafeBrowsingStatus.Unavailable(context.getString(R.string.b32_settings_safe_browsing_no_page)))
        return
    }
    GeckoSiteData.safeBrowsingStatus(runtime) { status ->
        if (status == "google4") {
            result(SafeBrowsingStatus.Available(context.getString(R.string.b32_settings_safe_browsing_google)))
        } else {
            val reason = when (status) {
                "missing-key" -> R.string.b32_settings_safe_browsing_missing_key
                "no-provider" -> R.string.b32_settings_safe_browsing_unavailable
                "updates-off" -> R.string.b32_settings_safe_browsing_updates_off
                "waiting" -> R.string.b32_settings_safe_browsing_waiting
                else -> R.string.b32_settings_safe_browsing_status_error
            }
            result(SafeBrowsingStatus.Unavailable(context.getString(reason)))
        }
    }
}
