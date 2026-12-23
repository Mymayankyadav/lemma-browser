// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.lemma.browser.shell.settings.AutoplayMode
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.LemmaSessionRuntime.Permission

internal enum class StoredSitePermission(
    val sitePermission: SitePermission,
    val type: Int,
    val enginePermission: Permission,
) {
    LOCATION(SitePermission.LOCATION, PermissionDelegate.PERMISSION_GEOLOCATION, Permission.LOCATION),
    AUDIBLE_AUTOPLAY(SitePermission.AUTOPLAY, PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE, Permission.AUTOPLAY_AUDIBLE),
    SILENT_AUTOPLAY(SitePermission.AUTOPLAY, PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE, Permission.AUTOPLAY_INAUDIBLE),
    PROTECTED_CONTENT(
        SitePermission.PROTECTED_CONTENT,
        PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
        Permission.PROTECTED_CONTENT,
    ),
    STORAGE(SitePermission.STORAGE, PermissionDelegate.PERMISSION_PERSISTENT_STORAGE, Permission.STORAGE);

    companion object {
        fun ofType(type: Int) = entries.firstOrNull { it.type == type }
    }
}

internal fun PermissionState.toGeckoPermissionValue(): Int = when (this) {
    PermissionState.ON -> ContentPermission.VALUE_ALLOW
    PermissionState.OFF -> ContentPermission.VALUE_DENY
    PermissionState.ASK -> ContentPermission.VALUE_PROMPT
}

internal fun geckoPermissionState(value: Int): PermissionState? = when (value) {
    ContentPermission.VALUE_ALLOW -> PermissionState.ON
    ContentPermission.VALUE_DENY -> PermissionState.OFF
    ContentPermission.VALUE_PROMPT -> PermissionState.ASK
    else -> null
}

internal fun autoplayPermissionState(audible: PermissionState, silent: PermissionState): PermissionState =
    if (audible == silent) audible else PermissionState.ASK

internal fun AutoplayMode.permissionState(audible: Boolean): PermissionState = when (this) {
    AutoplayMode.ALLOW -> PermissionState.ON
    AutoplayMode.BLOCK_ALL -> PermissionState.OFF
    AutoplayMode.BLOCK_AUDIBLE -> if (audible) PermissionState.OFF else PermissionState.ON
}

/** The native experiment attributes only a current top-level requester. Everything else needs Paste. */
internal fun clipboardRequestState(
    topOrigin: BrowserOrigin?,
    requestingOrigin: BrowserOrigin?,
    configured: PermissionState,
    foreground: Boolean,
): PermissionState = when {
    topOrigin == null || !foreground || configured == PermissionState.OFF -> PermissionState.OFF
    requestingOrigin != topOrigin -> PermissionState.ASK
    else -> configured
}

/** Reset covers editable site defaults in Settings as well as the switches visible in this sheet. */
internal val resettableSitePermissions: List<SitePermission> = SitePermission.entries.filterNot {
    it == SitePermission.NOTIFICATIONS
}

/** The site may ask. Neither a default nor a saved exception authorizes a post. */
internal fun noticeQuestionState(line: Boolean, privateMode: Boolean, defaults: PermissionState, site: PermissionState?) =
    if (!line || privateMode || defaults == PermissionState.OFF || site == PermissionState.OFF) PermissionState.OFF
    else PermissionState.ASK
