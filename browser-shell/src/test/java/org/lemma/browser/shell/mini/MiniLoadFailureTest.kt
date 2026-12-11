// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.lemma.browser.shell.chrome.BrowserError
import org.mozilla.geckoview.WebRequestError

/** Bug #78: a site that cannot load left the mini window blank, with no address and no way to retry. */
class MiniLoadFailureTest {
    @Test
    fun anUnknownHostShowsTheSameErrorAsTheFullBrowser() {
        val failure = miniLoadFailure("https://goggle.com/",
            WebRequestError(WebRequestError.ERROR_UNKNOWN_HOST, WebRequestError.ERROR_CATEGORY_URI))

        assertEquals(BrowserError.DNS, failure.type)
        assertEquals("https://goggle.com/", failure.address)
        assertEquals(WebRequestError.ERROR_UNKNOWN_HOST, failure.code)
    }

    @Test
    fun theErrorStaysUntilAWebPageStarts() {
        val failure = miniLoadFailure("https://goggle.com/",
            WebRequestError(WebRequestError.ERROR_NET_TIMEOUT, WebRequestError.ERROR_CATEGORY_NETWORK))

        // The full shell answers the error with a blank data document; that must not clear the mini error page.
        assertSame(failure, miniFailureAfterPageStart(failure, "data:text/html,%3C!doctype%20html%3E"))
        assertSame(failure, miniFailureAfterPageStart(failure, "about:blank"))
        assertNull(miniFailureAfterPageStart(failure, "https://goggle.com/"))
        assertNull(miniFailureAfterPageStart(failure, "https://www.google.com/search?q=goggle.com"))
        assertNull(miniFailureAfterPageStart(null, "https://en.wikipedia.org/"))
    }
}
