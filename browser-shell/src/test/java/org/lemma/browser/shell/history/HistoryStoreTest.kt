// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryStoreTest {
    @Test fun recordsOnlyNavigableWebAddresses() {
        assertEquals("https://example.invalid/a?q=%E2%98%85", historyAddress("https://example.invalid/a?q=★"))
        assertNull(historyAddress("about:blank"))
        assertNull(historyAddress("file:///data/local/tmp/test"))
        assertNull(historyAddress("https://user:secret@example.invalid/"))
        assertNull(historyAddress("https://example.invalid/" + "a".repeat(8192)))
    }
}
