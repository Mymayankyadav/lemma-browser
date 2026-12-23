// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinePageGesturesTest {
    @Test fun sixtyFourDownAndReleaseIsTheFirstCompletePull() {
        assertTrue(LinePageGestures.pull(0f, 63.99f, true, true) < 1f)
        assertEquals(1f, LinePageGestures.pull(0f, 64f, true, true), 0f)
        assertEquals(1f, LinePageGestures.pull(-1f, 86f, true, true), 0f)
    }

    @Test fun movingFromElsewhereToTheTopOrAcrossThePageNeverCounts() {
        assertEquals(0f, LinePageGestures.pull(0f, 90f, false, true), 0f)
        assertEquals(0f, LinePageGestures.pull(0f, 90f, true, false), 0f)
        assertEquals(0f, LinePageGestures.pull(70f, 64f, true, true), 0f)
        assertEquals(0f, LinePageGestures.pull(0f, -90f, true, true), 0f)
    }

    @Test fun spreadingTextChangesTenPercentAtATimeAndClampsBothEdges() {
        assertEquals(130, LinePageGestures.size(110, 110f, 130f))
        assertEquals(120, LinePageGestures.size(110, 110f, 124f))
        assertEquals(90, LinePageGestures.size(110, 110f, 10f))
        assertEquals(200, LinePageGestures.size(110, 110f, 420f))
        assertEquals(110, LinePageGestures.size(110, 0f, 125f))
    }
}
