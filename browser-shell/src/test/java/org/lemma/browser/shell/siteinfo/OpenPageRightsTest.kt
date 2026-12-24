// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.SitePermission.*
import java.time.LocalDate

class OpenPageRightsTest {
    private val first = requireNotNull(BrowserOrigin.parse("https://one.example/start") { it })
    private val same = requireNotNull(BrowserOrigin.parse("https://one.example/next") { it })
    private val other = requireNotNull(BrowserOrigin.parse("https://one.example:444/next") { it })
    private var date = LocalDate.of(2026, 12, 31)
    private val rights = OpenPageRights { date }

    @Test fun oneRequestNeverBecomesAnOpenGrant() {
        for (kind in listOf(CAMERA, MICROPHONE, LOCATION, NOTIFICATIONS)) {
            rights.answer(first, setOf(kind), SiteAnswer.ONCE)
            assertFalse(rights.allows(first, kind))
        }
    }

    @Test fun anOpenCameraIsSpecificToTheOriginAndTab() {
        rights.answer(first, setOf(CAMERA), SiteAnswer.OPEN)
        assertTrue(rights.allows(same, CAMERA))
        assertFalse(rights.allows(other, CAMERA))
        assertFalse(rights.allows(first, MICROPHONE))
        assertFalse(OpenPageRights().allows(first, CAMERA))
    }

    @Test fun aChangedOriginCannotResumeAnOldGrantOnReturn() {
        rights.answer(first, setOf(CAMERA, MICROPHONE), SiteAnswer.OPEN)
        rights.answer(other, setOf(CAMERA), SiteAnswer.OPEN)
        assertFalse(rights.allows(first, CAMERA))
        assertFalse(rights.allows(first, MICROPHONE))
        assertTrue(rights.allows(other, CAMERA))
    }

    @Test fun refusalOrManualRemovalRetiresOnlyThatKind() {
        rights.answer(first, setOf(CAMERA, MICROPHONE, LOCATION), SiteAnswer.OPEN)
        rights.answer(first, setOf(CAMERA), SiteAnswer.NEVER)
        rights.forget(LOCATION)
        assertFalse(rights.allows(first, CAMERA))
        assertFalse(rights.allows(first, LOCATION))
        assertTrue(rights.allows(first, MICROPHONE))
    }

    @Test fun closingClearsBothPartsOfACapture() {
        rights.answer(first, setOf(CAMERA, MICROPHONE), SiteAnswer.OPEN)
        rights.clear()
        assertFalse(rights.allows(first, CAMERA))
        assertFalse(rights.allows(first, MICROPHONE))
    }

    @Test fun aLocationChoiceNeverCrossesMidnight() {
        rights.answer(first, setOf(LOCATION), SiteAnswer.OPEN)
        assertTrue(rights.allows(first, LOCATION))
        date = date.plusDays(1)
        assertFalse(rights.allows(first, LOCATION))
        date = date.minusDays(1)
        assertFalse(rights.allows(first, LOCATION))
    }
}
