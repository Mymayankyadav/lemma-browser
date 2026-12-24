// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.history.SiteRequest
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.AutoplayMode
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.MemoryPreferenceStorage
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission

class SitePermissionLogTest {
    private val site = checkNotNull(BrowserOrigin.parse("https://fixture.invalid"))
    private val other = checkNotNull(BrowserOrigin.parse("https://other.invalid"))
    private val camera = SitePermission.CAMERA
    private val mic = SitePermission.MICROPHONE
    private val saved = mutableListOf<SiteRequest>()
    private val use = mutableListOf<Triple<SiteRequest, Long, Int>>()
    private var now = 1L
    private val log = SitePermissionLog({ saved.add(it) }, { entry, at, minutes ->
        use.add(Triple(entry, at, minutes))
    }, { now })

    @Test fun automaticAndSharedAutoplayAnswersCannotAddRequests() {
        repeat(100) {
            for (state in listOf(PermissionState.ON, PermissionState.OFF)) {
                if (logOwnerQuestion(state)) log.record(site, SitePermission.AUTOPLAY, state)
            }
        }
        assertTrue(saved.isEmpty())
        for (reused in listOf(false, true)) {
            if (logOwnerQuestion(PermissionState.ASK, reused)) log.record(site, SitePermission.AUTOPLAY, PermissionState.ON)
        }
        assertEquals("AUTOPLAY", saved.single().permission)
    }

    @Test fun onlyObservedCaptureCountsAndEndsWithTheDocument() {
        log.record(site, camera, PermissionState.ON)
        log.record(site, mic, PermissionState.OFF)
        assertTrue(use.isEmpty())
        log.recording(other, setOf(camera, mic))
        assertTrue(use.isEmpty())
        now = 500
        log.recording(site, setOf(camera, mic))
        log.recording(site, setOf(camera, mic))
        assertEquals(listOf(Triple(saved.first(), now, 0)), use)
        now += 40 * 60_000L
        log.finishPage()
        assertEquals(Triple(saved.first(), now, 40), use.last())
        log.recording(site, setOf(camera))
        assertEquals(2, use.size)
    }

    @Test fun newerAnswersReplaceOlderRowsOnlyForSameSiteAndPermission() {
        log.record(site, camera, PermissionState.ON)
        now++
        log.record(other, camera, PermissionState.ASK)
        now++
        log.record(site, camera, PermissionState.OFF)
        now++
        log.record(site, mic, PermissionState.ON)
        assertEquals(listOf(saved[3], saved[2], saved[1]), recentActivity(saved))
        assertEquals("OFF", saved[2].answer)
        assertEquals("https://fixture.invalid", saved[2].site)
        log.recording(site, setOf(camera))
        assertTrue(use.isEmpty())
    }

    @Test fun takeBackAllLeavesNoGrantAndKeepsEveryRefusal() {
        val preferences = BrowserPreferences(MemoryPreferenceStorage())
        for (kind in SitePermission.entries) {
            val key = BrowserPreferences.permissionExceptions(kind)
            preferences.update(key) { it.set(site, PermissionState.ON).set(other, PermissionState.OFF) }
            preferences.set(BrowserPreferences.permissionDefault(kind),
                if (kind == mic) PermissionState.OFF else PermissionState.ON)
        }
        preferences.set(BrowserPreferences.Autoplay, AutoplayMode.ALLOW)
        takeBackSiteRights(preferences)
        for (kind in SitePermission.entries) {
            val entries = preferences[BrowserPreferences.permissionExceptions(kind)].entries
            assertEquals(mapOf(other to PermissionState.OFF), entries)
            val expected = when (kind) {
                SitePermission.JAVASCRIPT -> PermissionState.ON
                mic -> PermissionState.OFF
                else -> PermissionState.ASK
            }
            assertEquals(expected, preferences[BrowserPreferences.permissionDefault(kind)])
        }
        assertEquals(AutoplayMode.BLOCK_ALL, preferences[BrowserPreferences.Autoplay])
        val script = BrowserPreferences.permissionDefault(SitePermission.JAVASCRIPT)
        preferences.set(script, PermissionState.OFF)
        takeBackSiteRights(preferences)
        assertEquals(PermissionState.OFF, preferences[script])
    }
}
