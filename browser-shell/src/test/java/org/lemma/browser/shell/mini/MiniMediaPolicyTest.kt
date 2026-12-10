// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniMediaPolicyTest {
    @Test fun confirmedPlayingVideoUsesPictureInPicture() {
        val playback = MiniPlaybackState(playing = true, video = true)
        assertTrue(playback.wantsPictureInPicture)
        assertTrue(miniPictureInPictureAllowed(playback, hasSelectedTab = true, obscured = false, phoneLocked = false))
    }

    @Test fun unclassifiedPlaybackAndKnownAudioUseOnlyTheMediaNotification() {
        for (video in listOf(null, false)) {
            val playback = MiniPlaybackState(playing = true, video = video)
            assertFalse(playback.wantsPictureInPicture)
            assertFalse(miniPictureInPictureAllowed(playback, hasSelectedTab = true, obscured = false, phoneLocked = false))
        }
    }

    @Test fun stoppedPlaybackNeverStartsPictureInPicture() {
        for (video in listOf(true, false, null)) {
            assertFalse(miniPictureInPictureAllowed(
                MiniPlaybackState(playing = false, video = video),
                hasSelectedTab = true, obscured = false, phoneLocked = false,
            ))
        }
    }

    @Test fun approvalsLocksAndMissingTabsCannotRevealAMediaPage() {
        val video = MiniPlaybackState(playing = true, video = true)
        for (hasTab in listOf(false, true)) {
            for (obscured in listOf(false, true)) {
                for (locked in listOf(false, true)) {
                    if (!hasTab || obscured || locked) {
                        assertFalse(miniPictureInPictureAllowed(video, hasTab, obscured, locked))
                    }
                }
            }
        }
    }
}
