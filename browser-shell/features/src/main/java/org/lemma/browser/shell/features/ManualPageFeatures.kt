// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.GeckoSession

/** Features for the owner's current manual page. The isolated lookup runtime never installs them. */
internal class ManualPageFeatures(activity: Activity, privateMode: Boolean,
    sourceSession: (String) -> GeckoSession? = { null },
    navigationRules: BrowserNavigationRules? = null,
    selected: () -> Boolean,
) {
    init { runCatching { StagedHandoffFiles.sweep(activity.cacheDir) } }
    private val owner = OwnerInteraction(secureDialogs = privateMode) {
        selected() && !activity.isFinishing && !activity.isInPictureInPictureMode && activity.hasWindowFocus()
    }
    val media = if (privateMode) null else BrowserMedia(activity.applicationContext)
    val prompts = BrowserPrompts(activity, owner)
    val permissions = BrowserPermissions(activity, owner)
    val links = AppLinks(activity, owner)
    val downloads = BrowserDownloads(activity, owner, privateMode, sourceSession, navigationRules)

    fun download(response: WebResponse) = downloads.offer(response)

    fun unselect() { owner.cancel() }

    fun close() {
        unselect()
        media?.close()
        prompts.clearCaptures()
    }
}
