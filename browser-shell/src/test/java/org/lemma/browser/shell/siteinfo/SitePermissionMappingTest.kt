// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.shell.settings.AutoplayMode
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission

class SitePermissionMappingTest {
    @Test fun resetIncludesJavascriptAndPersistentStorageEvenThoughTheyAreSettingsOnly() {
        assertEquals(SitePermission.entries.filterNot { it == SitePermission.NOTIFICATIONS }.toSet(),
            resettableSitePermissions.toSet())
        org.junit.Assert.assertTrue(SitePermission.JAVASCRIPT in resettableSitePermissions)
        org.junit.Assert.assertTrue(SitePermission.STORAGE in resettableSitePermissions)
    }

    @Test fun unattributedClipboardRequestsKeepNativeAskAndNeverInheritAutomaticAllow() {
        val top = BrowserOrigin.parse("https://fixture.invalid")!!
        for (configured in listOf(PermissionState.ON, PermissionState.ASK)) {
            assertEquals(PermissionState.ASK, clipboardRequestState(top, null, configured, true))
            assertEquals(PermissionState.ASK, clipboardRequestState(top,
                BrowserOrigin.parse("https://embedded.invalid"), configured, true))
        }
        assertEquals(PermissionState.ON, clipboardRequestState(top, top, PermissionState.ON, true))
        assertEquals(PermissionState.OFF, clipboardRequestState(top, null, PermissionState.OFF, true))
        assertEquals(PermissionState.OFF, clipboardRequestState(top, top, PermissionState.ON, false))
        assertEquals(PermissionState.OFF, clipboardRequestState(null, top, PermissionState.ON, true))
    }

    @Test fun contentPermissionValuesMatchUserFacingStates() {
        assertEquals(ContentPermission.VALUE_ALLOW, PermissionState.ON.toGeckoPermissionValue())
        assertEquals(ContentPermission.VALUE_DENY, PermissionState.OFF.toGeckoPermissionValue())
        assertEquals(ContentPermission.VALUE_PROMPT, PermissionState.ASK.toGeckoPermissionValue())
        PermissionState.entries.forEach { state ->
            assertEquals(state, geckoPermissionState(state.toGeckoPermissionValue()))
        }
        assertNull(geckoPermissionState(0))
        assertNull(geckoPermissionState(9))
    }

    @Test fun knownContentPermissionTypesUseTheCorrespondingSiteControl() {
        assertEquals(SitePermission.LOCATION,
            StoredSitePermission.ofType(PermissionDelegate.PERMISSION_GEOLOCATION)?.sitePermission)
        assertEquals(SitePermission.PROTECTED_CONTENT,
            StoredSitePermission.ofType(PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS)?.sitePermission)
        assertEquals(SitePermission.AUTOPLAY,
            StoredSitePermission.ofType(PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE)?.sitePermission)
        assertEquals(SitePermission.AUTOPLAY,
            StoredSitePermission.ofType(PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE)?.sitePermission)
        assertEquals(SitePermission.STORAGE,
            StoredSitePermission.ofType(PermissionDelegate.PERMISSION_PERSISTENT_STORAGE)?.sitePermission)
        assertNull(StoredSitePermission.ofType(PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION))
        assertNull(StoredSitePermission.ofType(PermissionDelegate.PERMISSION_TRACKING))
    }

    @Test fun anAutoplayOverrideControlsAudibleAndSilentMediaAndDefaultsCanDiffer() {
        assertEquals(PermissionState.ON, autoplayRow(AutoplayMode.ALLOW))
        assertEquals(PermissionState.OFF, autoplayRow(AutoplayMode.BLOCK_ALL))
        assertEquals(PermissionState.ASK, autoplayRow(AutoplayMode.BLOCK_AUDIBLE))
        assertEquals(PermissionState.OFF, AutoplayMode.BLOCK_AUDIBLE.permissionState(audible = true))
        assertEquals(PermissionState.ON, AutoplayMode.BLOCK_AUDIBLE.permissionState(audible = false))
    }

    private fun autoplayRow(mode: AutoplayMode): PermissionState =
        autoplayPermissionState(mode.permissionState(audible = true), mode.permissionState(audible = false))
}
