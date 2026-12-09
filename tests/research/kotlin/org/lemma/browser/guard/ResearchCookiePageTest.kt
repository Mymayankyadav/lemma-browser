// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import org.junit.Assert.*
import org.junit.Test

class ResearchCookiePageTest {
    @Test fun acceptsIndependentDelegateOrdersButAdvancesOnlyOnce() {
        for (titleFirst in listOf(true, false)) {
            val page = ResearchCookiePage(URL, "B6:none")
            page.start(URL)
            page.location(URL)
            if (titleFirst) page.title("B6:none") else page.stopped(true)
            assertFalse(page.takeReady())
            if (titleFirst) page.stopped(true) else page.title("B6:none")
            assertTrue(page.takeReady())
            assertFalse(page.takeReady())
        }
    }

    @Test fun aboutBlankOldTitlesAndActualCookiesDoNotPassTheProbe() {
        val page = ResearchCookiePage(URL, "B6:none")
        page.start("about:blank")
        page.location("about:blank")
        page.stopped(true)
        page.title("B6:none")
        assertFalse(page.takeReady())
        page.start(URL)
        page.location(URL)
        page.title("B6:personal")
        page.stopped(true)
        assertFalse(page.takeReady())
        assertTrue(page.evidence().contains("observed=B6:personal"))
        page.title("B6:none")
        assertTrue(page.takeReady())
    }

    private companion object { const val URL = "http://127.0.0.1:8765/b6/read" }
}
