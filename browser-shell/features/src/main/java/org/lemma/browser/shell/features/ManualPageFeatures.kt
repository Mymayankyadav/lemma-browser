// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebResponse

/** Features for the owner's current manual page. The isolated lookup runtime never installs them. */
internal class ManualPageFeatures(activity: Activity, privateMode: Boolean, selected: () -> Boolean) {
    private val owner = OwnerInteraction {
        selected() && !activity.isFinishing && !activity.isInPictureInPictureMode && activity.hasWindowFocus()
    }
    private val media = if (privateMode) null else BrowserMedia(activity.applicationContext)
    val prompts = BrowserPrompts(activity, owner)
    val permissions = BrowserPermissions(activity, owner)
    val links = AppLinks(activity, owner)
    private val downloads = BrowserDownloads(activity, owner)

    fun enableBackgroundMedia(session: GeckoSession) {
        if (media == null) return
        session.settings.setSuspendMediaWhenInactive(false)
        session.mediaSessionDelegate = media
    }

    fun download(response: WebResponse) = downloads.offer(response)

    fun unselect() { owner.cancel() }

    fun close() {
        unselect()
        media?.close()
        prompts.clearCaptures()
    }
}
