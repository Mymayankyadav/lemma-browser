// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.*
import org.junit.Test

class DownloadSizeTest {
    @Test fun onlySuccessfulExactLengthsBecomeVisibleSizeWords() {
        assertEquals(340_000L, downloadSize(true, 340_000))
        assertEquals(0L, downloadSize(true, 0))
        assertEquals(1_500L, DOWNLOAD_SIZE_DEADLINE_MILLIS)
        assertNull(downloadSize(null))
        assertNull(downloadSize(false, 340_000))
        assertNull(downloadSize(null, 340_000))
        assertNull(downloadSize(true, null))
        assertEquals(9_007_199_254_740_991L, downloadSize(true, 9_007_199_254_740_991L))
        for (value in listOf(-1L, "340000", 3.5, 9_007_199_254_740_992L, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(downloadSize(true, value))
        }
    }
}
