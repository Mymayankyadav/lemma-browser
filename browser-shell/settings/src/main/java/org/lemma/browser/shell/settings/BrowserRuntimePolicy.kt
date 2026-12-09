// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

/** Private protection is a process invariant, not an overridable personal preference. */
internal data class BrowserRuntimePolicy(
    val httpsOnly: Boolean,
    val strictTracking: Boolean,
    val blockThirdPartyCookies: Boolean,
    val suspendBackgroundMedia: Boolean,
) {
    companion object {
        fun resolve(
            privateMode: Boolean,
            httpsOnly: Boolean,
            tracking: TrackingProtectionMode,
            cookies: ThirdPartyCookieMode,
            backgroundPlay: Boolean,
            retainedForUndo: Boolean = false,
        ) = BrowserRuntimePolicy(
            httpsOnly = privateMode || httpsOnly,
            strictTracking = privateMode || tracking == TrackingProtectionMode.STRICT,
            blockThirdPartyCookies = privateMode || cookies == ThirdPartyCookieMode.BLOCK,
            suspendBackgroundMedia = privateMode || retainedForUndo || !backgroundPlay,
        )
    }
}
