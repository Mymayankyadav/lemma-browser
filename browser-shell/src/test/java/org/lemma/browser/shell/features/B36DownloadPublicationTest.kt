// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class B36DownloadPublicationTest {
    @Test fun provenanceUsesTheAllocatedLocationBeforePublication() {
        for (location in listOf("content://media/external/downloads/37", "file:///Downloads/lecture%20(1).mp4")) {
            val events = mutableListOf<String>()
            val record: BeforeDownloadPublish = { saved ->
                events.add("record $saved")
                Runnable { events.add("rollback") }
            }
            publishDownload(location, record) { events.add("publish") }
            assertEquals(listOf("record $location", "publish"), events)
        }
    }

    @Test fun failureToRecordProvenancePreventsPublication() {
        var published = false
        assertThrows(IOException::class.java) {
            publishDownload("content://media/external/downloads/37", { throw IOException("metadata unavailable") }) {
                published = true
            }
        }
        assertFalse(published)
    }

    @Test fun failureToPublishRollsBackTheProvenance() {
        var recorded = false
        assertThrows(IOException::class.java) {
            publishDownload("content://media/external/downloads/37", {
                recorded = true
                Runnable { recorded = false }
            }) {
                assertTrue(recorded)
                throw IOException("publication failed")
            }
        }
        assertFalse(recorded)
    }
}
