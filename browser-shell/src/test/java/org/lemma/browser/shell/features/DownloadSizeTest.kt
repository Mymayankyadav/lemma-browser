// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DownloadSizeTest {
    @Test fun onlySuccessfulExactLengthsBecomeVisibleSizeWords() {
        assertEquals(340_000L, downloadSize(JSONObject().put("ok", true).put("size", 340_000)))
        assertEquals(0L, downloadSize(JSONObject().put("ok", true).put("size", 0)))
        assertEquals(1_500L, DOWNLOAD_SIZE_DEADLINE_MILLIS)
        assertNull(downloadSize(null))
        assertNull(downloadSize(JSONObject().put("ok", false).put("size", 340_000)))
        assertNull(downloadSize(JSONObject().put("ok", true)))
        for (value in listOf(-1L, "340000", 3.5, 9_007_199_254_740_992L)) {
            assertNull(downloadSize(JSONObject().put("ok", true).put("size", value)))
        }
    }
}
