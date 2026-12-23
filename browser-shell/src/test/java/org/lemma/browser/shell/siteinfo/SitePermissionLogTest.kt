// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.history.SiteRequest
import org.lemma.browser.shell.settings.BrowserOrigin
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
}
