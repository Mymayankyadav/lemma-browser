// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebAddressTest {
    @Test fun acceptsWebAddressesAndDefaultsToHttps() {
        assertEquals("https://example.test/path?filter=1#part", addressFromInput(" example.test/path?filter=1#part "))
        assertEquals("http://127.0.0.1:8765/", addressFromInput("http://127.0.0.1:8765/"))
        assertEquals("https://[::1]:8443/", addressFromInput("[::1]:8443/"))
        assertEquals("https://example.test/?next=https://other.test/", addressFromInput("example.test/?next=https://other.test/"))
    }

    @Test fun rejectsCredentialsAndNonWebInput() {
        listOf("", "open a site", "https://", "https://example.test:99999", "user:pass@example.test",
            "file:///tmp/book", "javascript:alert(1)", "data:text/plain,book", "//example.test").forEach {
            assertNull(it, addressFromInput(it))
        }
    }
}
