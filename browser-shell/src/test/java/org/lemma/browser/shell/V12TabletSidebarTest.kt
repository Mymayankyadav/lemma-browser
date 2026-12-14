// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** B43 · the tablet rail of the v12 browser frames. */
class V12TabletSidebarTest {
    @Test fun theRailIsTheAppsNavigationInItsOrderAndNoneIsCurrentInTheBrowser() {
        assertEquals(listOf("today", "study", "calendar", "life", "progress"), V12TabletSidebar.RAIL.map { it.first })
        // B44 (#89): the browser is none of these destinations, so the rail no longer shows Life as current.
        assertEquals(null, V12TabletSidebar.CURRENT)
    }

    @Test fun theRailAndTheSidebarFitBesideAPage() {
        // 72 + 216 dp leave a 1180 dp tablet 892 dp for the page, still above the browser's wide threshold of 700.
        assertTrue(1180 - V12TabletSidebar.RAIL_WIDTH - V12TabletSidebar.LIBRARY_WIDTH > 700)
    }
}
