// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineSentencePlaybackTest {
    @Test fun oneSentenceAtATimeWhilePlayingOrPaused() {
        val cursor = ListenCursor(3)
        cursor.rendered(300)
        cursor.rendered(800)
        cursor.rendered(1200)
        cursor.play()
        cursor.moveTo(220)
        cursor.selectSentence(cursor.currentSentence + 1)
        assertEquals(300L, cursor.positionMillis)
        assertTrue(cursor.playing)
        cursor.pause()
        cursor.selectSentence(cursor.currentSentence + 1)
        assertEquals(1100L, cursor.positionMillis)
        cursor.selectSentence(cursor.currentSentence - 1)
        assertEquals(300L, cursor.positionMillis)
        assertFalse(cursor.playing)
    }

    @Test fun selectingAtTheBufferBoundaryWaitsForTheNextClip() {
        val cursor = ListenCursor(3)
        cursor.rendered(290)
        cursor.selectSentence(5)
        assertEquals(290L, cursor.positionMillis)
        cursor.rendered(730)
        assertEquals(SpeechPosition(1, 0), cursor.point())
        cursor.selectSentence(-1)
        assertEquals(SpeechPosition(0, 0), cursor.point())
    }
}
