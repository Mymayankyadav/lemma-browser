// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.agent.media.verifyDirectMediaFile
import org.lemma.browser.rules.Decision
import org.lemma.browser.shell.media.MediaOption
import org.lemma.browser.shell.media.mediaOptions
import java.io.File
import java.net.URI

class B36MediaOptionsTest {
    private val address = "https://lectures.fixture.invalid"

    @Test fun directRequiresKnownExtensionAndClearDecoderEvidence() {
        for (extension in listOf("mp4", "webm", "mp3", "m4a")) {
            val uri = "$address/source.${extension.uppercase()}?token=synthetic#track"
            assertEquals(MediaSource.DIRECT, MediaSource.classify(uri, MediaSource.DIRECT))
            assertEquals(MediaSource.UNKNOWN, MediaSource.classify(uri, MediaSource.UNKNOWN))
            assertEquals(MediaSource.PROTECTED, MediaSource.classify(uri, MediaSource.DIRECT, eme = true))
        }
        for (uri in listOf("$address/extensionless", "$address/sound.wav", "file:///sound.mp3",
            "https://user:fixture@lectures.fixture.invalid/source.mp4")) {
            assertEquals(MediaSource.UNKNOWN, MediaSource.classify(uri, MediaSource.DIRECT))
        }
    }

    @Test fun streamAndEmeTakePrecedenceOverAFileSuffix() {
        for (uri in listOf("$address/a.m3u8?name=mp4", "$address/b.mpd", "blob:$address/fixture")) {
            assertEquals(MediaSource.STREAM, MediaSource.classify(uri, MediaSource.DIRECT))
            assertEquals(MediaSource.PROTECTED, MediaSource.classify(uri, MediaSource.PROTECTED))
        }
        assertEquals(MediaSource.STREAM, MediaSource.classify("$address/a.mp4", MediaSource.STREAM))
    }

    @Test fun eligibleRowsKeepTheSpecifiedOrder() {
        val all = listOf(MediaOption.SITE_DOWNLOAD, MediaOption.SAVE_FILE, MediaOption.APP,
            MediaOption.CAPTIONS, MediaOption.MOMENT, MediaOption.LOOKUP)
        for (decision in listOf(Decision.ASK_EVERY_TIME, Decision.ALLOW)) {
            assertEquals(all, mediaOptions(MediaSource.DIRECT, decision, true, true, true, true))
        }
        assertEquals(all.drop(2), mediaOptions(MediaSource.DIRECT, Decision.BLOCKED, true, true, true, true))
        assertEquals(listOf(MediaOption.SAVE_FILE, MediaOption.MOMENT),
            mediaOptions(MediaSource.DIRECT, Decision.ASK_EVERY_TIME, false, false, false, false))
    }

    @Test fun offAskAndProtectedRowsNeverFallThroughToSavingOrAdvice() {
        for (source in listOf(MediaSource.STREAM, MediaSource.PROTECTED, MediaSource.UNKNOWN)) {
            val rows = mediaOptions(source, Decision.ALLOW, true, true, true, true)
            assertFalse(rows.any { it == MediaOption.SAVE_FILE || it == MediaOption.SITE_DOWNLOAD || it == MediaOption.LOOKUP })
            assertEquals(source != MediaSource.UNKNOWN, MediaOption.WHY in rows)
            assertTrue(MediaOption.MOMENT in rows)
        }
    }

    @Test fun aStagedFileIsValidatedIndependentlyOfLivePlayerEvidence() {
        val data = sequenceOf(File("testing/fixtures/b36"), File("../testing/fixtures/b36")).first(File::isDirectory)
        val path = URI("$address/direct.mp4")
        assertTrue(verifyDirectMediaFile(File(data, "direct.mp4"), path, "video/mp4"))
        assertFalse(verifyDirectMediaFile(File(data, "protected.mp4"), path, "video/mp4"))
        assertFalse(verifyDirectMediaFile(File(data, "playlist.m3u8"), path, "video/mp4"))
        assertFalse(verifyDirectMediaFile(File(data, "manifest.mpd"), path, "application/octet-stream"))
    }
}
