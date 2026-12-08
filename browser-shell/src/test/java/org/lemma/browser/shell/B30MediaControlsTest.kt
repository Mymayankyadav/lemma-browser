// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B30MediaControlsTest {
    private val clip = "https://example.test/clip.mp4"
    private val otherClip = "https://example.test/other.mp4"

    @Test
    fun controlsRequireTheExactActiveMediaSource() {
        assertTrue(menuMediaTargetMatches(clip, clip, null))
        assertTrue(menuMediaTargetMatches(clip, null, clip))
        assertFalse(menuMediaTargetMatches(clip, null, null))
        assertFalse(menuMediaTargetMatches(clip, otherClip, clip))
        assertFalse(menuMediaTargetMatches(clip, "$clip?other=1", null))
        assertFalse(menuMediaTargetMatches(null, null, null))
    }

    @Test
    fun loopTracksTheRemainingTimeAtTheCurrentRate() {
        assertEquals(7925L, menuMediaLoopDelayMillis(position = 2.0, duration = 10.0, rate = 1.0))
        assertEquals(3925L, menuMediaLoopDelayMillis(position = 2.0, duration = 10.0, rate = 2.0))
        assertEquals(0L, menuMediaLoopDelayMillis(position = 10.0, duration = 10.0, rate = 1.0))
        assertEquals(95L, menuMediaLoopDelayMillis(position = 0.0, duration = 0.1, rate = 1.0))
    }

    @Test
    fun loopWaitsForValidFinitePlayback() {
        assertNull(menuMediaLoopDelayMillis(position = 2.0, duration = Double.POSITIVE_INFINITY, rate = 1.0))
        assertNull(menuMediaLoopDelayMillis(position = Double.NaN, duration = 10.0, rate = 1.0))
        assertNull(menuMediaLoopDelayMillis(position = 2.0, duration = 10.0, rate = 0.0))
        assertNull(menuMediaLoopDelayMillis(position = 2.0, duration = 10.0, rate = -1.0))
    }
}
