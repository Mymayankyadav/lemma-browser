// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.settings.*
import org.lemma.browser.shell.siteinfo.noticeQuestionState

class PageQuestionsTest {
    private val key = BrowserPreferences.permissionDefault(SitePermission.NOTIFICATIONS)
    private val lineKey = BrowserPreferences.LineNoticeDefault

    @Test fun theFirstMessageIsOrdinaryAndTheSecondOffersMute() {
        val page = PageMessages()
        assertEquals(false, page.begin())
        assertEquals(true, page.begin())
        assertEquals(true, page.begin())
    }

    @Test fun suppressionIsForThisDocumentOnly() {
        val page = PageMessages()
        page.begin()
        page.begin()
        page.mute()
        assertTrue(page.muted)
        assertNull(page.begin())
        assertNull(page.begin())
        assertFalse(PageMessages().muted)
        assertEquals(false, PageMessages().begin())
    }

    @Test fun absentDefaultAsksOnlyInLineAndAnExplicitOffSurvives() {
        val storage = MemoryPreferenceStorage()
        val settings = BrowserPreferences(storage)
        assertEquals(PermissionState.OFF, settings[key])
        assertEquals(PermissionState.ASK, settings[lineKey])
        settings.set(lineKey, PermissionState.OFF)
        val fresh = BrowserPreferences(storage)
        assertEquals(PermissionState.OFF, fresh[lineKey])
        assertEquals(PermissionState.OFF, fresh[key])
        assertEquals(PermissionState.OFF, noticeQuestionState(true, false, fresh[lineKey], null))
    }

    @Test fun blockedMalformedAndPrivateRequestsNeverGrant() {
        val settings = BrowserPreferences(MemoryPreferenceStorage(mapOf(key.storageId to "unsupported")))
        assertEquals(PermissionState.OFF, settings[lineKey])
        for (choice in PermissionState.entries) {
            assertEquals(PermissionState.OFF, noticeQuestionState(false, false, choice, null))
            assertEquals(PermissionState.OFF, noticeQuestionState(true, true, choice, null))
            assertEquals(PermissionState.OFF, noticeQuestionState(true, false, choice, PermissionState.OFF))
            assertEquals(PermissionState.OFF, noticeQuestionState(true, false, PermissionState.OFF, choice))
        }
    }

    @Test fun savedOnIsNeverPermissionToPost() {
        assertEquals(PermissionState.ASK, noticeQuestionState(true, false, PermissionState.ON, PermissionState.ON))
    }
}
