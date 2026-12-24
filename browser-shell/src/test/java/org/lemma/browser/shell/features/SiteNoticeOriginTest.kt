// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.settings.BrowserOrigin

class SiteNoticeOriginTest {
    private val origin = "http://127.0.0.1:8080"
    private val site = checkNotNull(BrowserOrigin.parse(origin))
    private val context = "gvctx706572736f6e616c"
    private val suffix = "^geckoViewUserContextId=$context"

    @Test fun fullGeckoPrincipalBelongsOnlyToTheExactSiteAndSession() {
        assertNull(BrowserOrigin.parse(origin + suffix))
        assertTrue(site.ownsNotice(origin + suffix, context))
        assertFalse(site.ownsNotice(origin + suffix, "gvctx1234"))
        assertFalse(site.ownsNotice("http://127.0.0.1:8081$suffix", context))
        assertFalse(site.ownsNotice("https://127.0.0.1:8080$suffix", context))
        assertFalse(site.ownsNotice("http://127.0.0.2:8080$suffix", context))
    }

    @Test fun aBareOriginAndExtraAttributesCannotBorrowTheGrant() {
        assertFalse(site.ownsNotice(origin, context))
        assertFalse(site.ownsNotice("$origin^geckoViewUserContextId=", ""))
        assertFalse(site.ownsNotice("$origin$suffix&privateBrowsingId=1", context))
        assertFalse(site.ownsNotice("$origin$suffix&partitionKey=other", context))
        assertFalse(site.ownsNotice("$origin/$suffix", context))
    }
}
