// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceClearTest {
    private val keys = setOf("linePageStyle:a.invalid", "linePageStyle:b.invalid", "linePageStyle:orphan.invalid",
        "zoomSite:a.invalid", "download", "bookmark", "linePageStyleExtra")

    @Test fun everythingIncludesOrphansAndOnlyPageStylePreferences() {
        assertTrue(AppearanceClear.ALL.everything)
        assertEquals(keys.take(3), AppearanceClear.ALL.styleKeys(keys))
    }

    @Test fun aRangeClearsOnlyAffectedOriginsAndHostsWithoutARemainingVisit() {
        val clear = AppearanceClear.range(
            listOf("https://A.invalid:443/books/1", "https://b.invalid/folder/3", "https://b.invalid:8443/x"),
            listOf("https://b.invalid/elsewhere", "https://outside.invalid/"),
        )
        assertFalse(clear.everything)
        assertEquals(setOf("https://a.invalid", "https://b.invalid:8443"), clear.origins)
        assertEquals(listOf("linePageStyle:a.invalid"), clear.styleKeys(keys))
    }

    @Test fun preservingAnotherVisitPreservesItsSiteSettings() {
        val clear = AppearanceClear.range(listOf("https://a.invalid/one"), listOf("https://a.invalid/two"))
        assertTrue(clear.origins.isEmpty())
        assertTrue(clear.styleKeys(keys).isEmpty())
    }
}
