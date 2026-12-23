// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyPlaybackTest {
    @Test fun lineOptInAndTheOwnerSwitchMustBothBeOn() {
        val sessions = MediaPlaybackSessions<String>()
        val pauses = mutableListOf<String>()
        sessions.play(Playback("lecture", "", true))
        for ((line, quiet) in listOf(false to false, false to true, true to false)) {
            sessions.studyStarted(line, quiet) { pauses.add(it) }
        }
        assertTrue(pauses.isEmpty())
        sessions.studyStarted(true, true) { pauses.add(it) }
        assertEquals(listOf("lecture"), pauses)
    }

    @Test fun pauseAllActivePersonalPlayersOnceNeitherResumeNorStopAnything() {
        val sessions = MediaPlaybackSessions<String>()
        val pauses = mutableListOf<String>()
        sessions.play(Playback("lecture", "", true))
        sessions.play(Playback("paused", "", false))
        sessions.play(Playback("private", "", true), privateProfile = true)
        sessions.play(Playback("narration", "", true))
        repeat(2) {
            sessions.studyStarted(true, true) { id ->
                pauses.add(id)
                sessions.update(Playback(id, "", false))
            }
        }
        assertEquals(listOf("lecture", "narration"), pauses)
        assertEquals("private", sessions.current?.engine)
        sessions.remove("private")
        assertEquals(Playback("narration", "", false), sessions.current)
    }

    @Test fun callbacksCanRetireOrReplacePlayersWithoutPausingANewOne() {
        val sessions = MediaPlaybackSessions<String>()
        val pauses = mutableListOf<String>()
        for (engine in listOf("first", "removed", "restarted", "kept")) sessions.play(Playback(engine, "", true))
        sessions.studyStarted(true, true) { id ->
            pauses.add(id)
            if (id == "first") {
                sessions.remove("removed")
                sessions.play(Playback("restarted", "New page", true))
                sessions.play(Playback("new", "", true))
            }
        }
        assertEquals(listOf("first", "kept"), pauses)
        assertEquals("new", sessions.current?.engine)
    }
}
