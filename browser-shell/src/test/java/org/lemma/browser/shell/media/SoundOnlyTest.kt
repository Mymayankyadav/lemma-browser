// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.agent.media.MAX_STAGED_MEDIA_BYTES
import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.rules.Decision

class SoundOnlyTest {
    @Test fun theFileDecisionAloneCanOfferSoundAndOnlyForTheCurrentVideo() {
        for (kind in MediaSource.entries) for (policy in Decision.entries) {
            val canSave = MediaOption.SAVE_FILE in mediaOptions(kind, policy, true, false, false, false)
            assertEquals(kind == MediaSource.DIRECT && policy in setOf(Decision.ALLOW, Decision.ASK_EVERY_TIME),
                SoundOnly.offered(true, true, canSave, false))
            assertFalse(SoundOnly.offered(false, true, canSave, false))
            assertFalse(SoundOnly.offered(true, false, canSave, false))
            assertFalse(SoundOnly.offered(true, true, canSave, true))
        }
    }

    @Test fun skipMetadataAndVideoChooseOnlyTheFirstCompatibleTrack() {
        val types = listOf("application/id3", "video/avc", "audio/unknown", "audio/mp4a-latm", "audio/mp4a-latm")
        val track = checkNotNull(SoundOnly.choose(types, "mp4"))
        assertEquals(3, track.index)
        assertEquals("m4a", track.suffix)
        assertEquals("audio/mp4", mediaDownloadMime(track.suffix, false))
        for (audio in listOf("audio/opus", "audio/vorbis")) {
            val web = checkNotNull(SoundOnly.choose(listOf(audio, "video/x-vnd.on2.vp9"), "webm"))
            assertEquals(0, web.index)
            assertEquals("audio/webm", mediaDownloadMime(web.suffix, false))
        }
    }

    @Test fun nothingToExtractNeverFallsBackToVideo() {
        assertNull(SoundOnly.choose(emptyList(), "mp4"))
        assertNull(SoundOnly.choose(listOf("video/avc"), "mp4"))
        assertNull(SoundOnly.choose(listOf("audio/mp4a-latm"), "mp4"))
        assertNull(SoundOnly.choose(listOf("video/avc", "audio/unsupported"), "mp4"))
        assertNull(SoundOnly.choose(listOf("video/avc", "audio/mp4a-latm"), "m4a"))
        assertNull(SoundOnly.choose(listOf("video/avc", "audio/mp4a-latm"), "webm"))
    }

    @Test fun refuseEncryptedPartialEmptyOversizeOrReorderedSamples() {
        assertTrue(SoundOnly.packetAllowed(4, 0, -1, 0, 0))
        assertTrue(SoundOnly.packetAllowed(4, 10, 5, 1, MAX_STAGED_MEDIA_BYTES - 4))
        for (flags in listOf(2, 3, 4, 5, 7, 8)) assertFalse(SoundOnly.packetAllowed(4, 10, 5, flags, 0))
        assertFalse(SoundOnly.packetAllowed(0, 10, 5, 1, 0))
        assertFalse(SoundOnly.packetAllowed(1, 4, 5, 1, 0))
        assertFalse(SoundOnly.packetAllowed(5, 10, 5, 1, MAX_STAGED_MEDIA_BYTES - 4))
    }
}
