// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

class LineChromeTest {
    @Test fun onlyProvedSettledPagesShowTheLock() {
        val page = ToolbarState("https://unit.example", null, R.string.browser_connection_secure,
            false, false, 2, false, false, true, true, true, true, false, 100)
        val lock = Signs.drawable.line_icon_lock
        assertEquals(lock, lineStatusSign(page))
        assertNull(lineStatusSign(page.copy(address = null)))
        assertNull(lineStatusSign(page.copy(loading = true)))
        assertNull(lineStatusSign(page.copy(failed = true)))
        assertEquals(Signs.drawable.line_icon_wifioff, lineStatusSign(page.copy(failed = true, offline = true)))
        assertNotEquals(lock, lineStatusSign(page.copy(siteStatus = R.string.browser_connection_checking)))
        assertNotEquals(lock, lineStatusSign(page.copy(siteStatus = R.string.browser_connection_insecure)))
    }

    @Test fun directionsAndThresholdsAreIndependent() {
        assertNull(lineDirection(0f, 1f, true))
        assertNull(lineDirection(2f, 59f, false))
        assertEquals("pullBarDown", lineDirection(2f, 59f, true))
        assertEquals("barUp", lineDirection(-1f, -59f, true))
        assertEquals("barSideways", lineDirection(59f, -8f, true))
        assertFalse(lineGestureCompletes("pullBarDown", 55f, 110))
        assertTrue(lineGestureCompletes("pullBarDown", 56f, 500))
        assertTrue(lineGestureCompletes("pullBarDown", 20f, 25))
        assertFalse(lineGestureCompletes("pullBarDown", -100f, 30))
    }
}
