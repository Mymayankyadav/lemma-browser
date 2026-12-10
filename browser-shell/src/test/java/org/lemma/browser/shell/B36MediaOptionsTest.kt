// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.agent.media.screenMediaDownload
import org.lemma.browser.agent.media.verifyDirectMediaFile
import org.lemma.browser.agent.media.verifiedMediaSuffix
import org.lemma.browser.rules.Decision
import org.lemma.browser.shell.media.MediaOption
import org.lemma.browser.shell.media.mediaDocumentOrigin
import org.lemma.browser.shell.media.mediaDownloadMime
import org.lemma.browser.shell.media.mediaLookupTitle
import org.lemma.browser.shell.media.mediaOptions
import java.io.File
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    @Test fun theOwnerCanIdentifyAnHttpDocumentWithoutRelaxingItsSavePolicy() {
        val http = mediaDocumentOrigin(URI("http://127.0.0.1:8765/lecture#chapter"))
        assertEquals(http, mediaDocumentOrigin(URI("http://127.0.0.1:8765/another-page")))
        assertFalse(http == mediaDocumentOrigin(URI("https://127.0.0.1:8765/lecture")))
        assertFalse(http == mediaDocumentOrigin(URI("http://127.0.0.1:9000/lecture")))
        assertEquals(mediaDocumentOrigin(URI("https://LECTURES.fixture.invalid/")),
            mediaDocumentOrigin(URI("https://lectures.fixture.invalid:443/")))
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
        val site = URI("$address/download?id=17")
        assertEquals("mp4", verifiedMediaSuffix(File(data, "direct.mp4"), site, "video/mp4", siteOffered = true))
        assertEquals(null, verifiedMediaSuffix(File(data, "protected.mp4"), site, "video/mp4", siteOffered = true))
        assertEquals(null, verifiedMediaSuffix(File(data, "direct.mp4"), site, "video/mp4"))
        val generic = verifiedMediaSuffix(File(data, "direct.mp4"), path, "application/octet-stream")
        assertEquals("mp4", generic)
        assertEquals("video/mp4", mediaDownloadMime(checkNotNull(generic), video = true))
    }

    @Test fun mediaBehindAnOpaqueLeadingBoxCannotUseTheOrdinaryDriveDownloadPath() {
        val data = sequenceOf(File("testing/fixtures/b36"), File("../testing/fixtures/b36")).first(File::isDirectory)
        val cache = kotlin.io.path.createTempDirectory("lemma-b36").toFile()
        try {
            val free = ByteBuffer.allocate(560).putInt(560).put("free".toByteArray()).array()
            val mp4 = free + File(data, "direct.mp4").readBytes()
            val disguised = ByteArrayInputStream(mp4)
            assertEquals(null, screenMediaDownload(disguised, URI("$address/attachment"), "application/octet-stream", false, cache))
            val direct = screenMediaDownload(ByteArrayInputStream(mp4), URI("$address/direct.mp4"), "video/mp4", true, cache)
            assertTrue(checkNotNull(direct).use { it.readBytes().contentEquals(mp4) })
            val cancelled = screenMediaDownload(ByteArrayInputStream(mp4), URI("$address/direct.mp4"), "video/mp4", true, cache) { false }
            assertEquals(null, cancelled)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
            val ordinary = screenMediaDownload(ByteArrayInputStream("Fixture document".toByteArray()),
                URI("$address/document"), "text/plain", false, cache)
            assertEquals("Fixture document", checkNotNull(ordinary).use { it.reader().readText() })
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun companionTitleOmitsPossibleMediaAddresses() {
        assertEquals("Lecture", mediaLookupTitle("Lecture /media/course.mp4?token=synthetic#t=1"))
        assertEquals("Lecture", mediaLookupTitle("Lecture https://archive.invalid/course.mp4#t=15"))
    }

    @Test fun ordinaryDownloadsRejectDelayedDashMarkupAndKeepArchivesAndOfficeFiles() {
        val cache = kotlin.io.path.createTempDirectory("lemma-b36").toFile()
        try {
            val delayedManifest = "<?xml version=\"1.0\"?><!--${" ".repeat(1_024)}--><dash:MPD xmlns:dash=\"urn:mpeg:dash:schema:mpd:2011\"/>"
            val uri = URI("$address/attachment")
            assertEquals(null, screenMediaDownload(
                ByteArrayInputStream(delayedManifest.toByteArray()), uri, "application/xml", false, cache,
            ))
            val doctype = delayedManifest.replace("<dash:MPD", "<!DOCTYPE dash:MPD [<!ENTITY demo \"example\">]><dash:MPD")
            assertEquals(null, screenMediaDownload(
                ByteArrayInputStream(doctype.toByteArray()), uri, "application/octet-stream", false, cache,
            ))
            val prose = "Lecture handout\nExample playlist header #EXTM3U\nExample element <MPD>\n"
            val plainText = screenMediaDownload(ByteArrayInputStream(prose.toByteArray()),
                URI("$address/handout.txt"), "application/octet-stream", false, cache)
            assertEquals(prose, checkNotNull(plainText).reader().use { it.readText() })
            val xml = "<?xml version=\"1.0\"?><fixture><title>Lecture notes</title></fixture>"
            val checked = screenMediaDownload(ByteArrayInputStream(xml.toByteArray()), uri, "application/xml", false, cache)
            assertEquals(xml, checkNotNull(checked).bufferedReader().use { it.readText() })
            val zipped = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { archive ->
                    archive.putNextEntry(ZipEntry("lecture.txt"))
                    archive.write("Synthetic text".toByteArray())
                    archive.closeEntry()
                }
            }.toByteArray()
            for (mime in listOf("application/zip", "application/octet-stream",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")) {
                val ordinary = screenMediaDownload(ByteArrayInputStream(zipped), uri, mime, false, cache)
                assertTrue(checkNotNull(ordinary).use { it.readBytes().contentEquals(zipped) })
            }
            val gzip = ByteArrayOutputStream().apply {
                GZIPOutputStream(this).use { it.write("Lecture notes".toByteArray()) }
            }.toByteArray()
            for (mime in listOf("application/gzip", "application/octet-stream")) {
                val ordinary = screenMediaDownload(ByteArrayInputStream(gzip), URI("$address/notes.gz"), mime, false, cache)
                assertTrue(checkNotNull(ordinary).use { it.readBytes().contentEquals(gzip) })
            }
            val compoundFile = ByteArray(512).apply {
                byteArrayOf(0xd0.toByte(), 0xcf.toByte(), 0x11, 0xe0.toByte(), 0xa1.toByte(), 0xb1.toByte(), 0x1a, 0xe1.toByte())
                    .copyInto(this)
            }
            for (mime in listOf("application/vnd.ms-excel", "application/octet-stream")) {
                val ordinary = screenMediaDownload(ByteArrayInputStream(compoundFile), URI("$address/ledger.xls"), mime, false, cache)
                assertTrue(checkNotNull(ordinary).use { it.readBytes().contentEquals(compoundFile) })
            }
            assertEquals(null, screenMediaDownload(
                ByteArrayInputStream(gzip), URI("$address/playlist.m3u8"), "application/gzip", false, cache,
            ))
            assertEquals(null, screenMediaDownload(
                ByteArrayInputStream(delayedManifest.toByteArray()), URI("$address/notes.gz"), "application/gzip", false, cache,
            ))
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun largeOrdinaryTextCanDownloadButAnMpdAfterALongPrologueCannot() {
        val cache = kotlin.io.path.createTempDirectory("lemma-b36").toFile()
        try {
            val largeText = ByteArray(16 * 1024 * 1024 + 1) { 'a'.code.toByte() }
            val ordinary = screenMediaDownload(ByteArrayInputStream(largeText),
                URI("$address/notes.txt"), "text/plain", false, cache)
            assertEquals(largeText.size.toLong(), checkNotNull(ordinary).use { it.transferTo(OutputStream.nullOutputStream()) })
            val delayedManifest = SequenceInputStream(ByteArrayInputStream("<!--".toByteArray()),
                SequenceInputStream(ByteArrayInputStream(largeText),
                    ByteArrayInputStream("--><delivery:MPD xmlns:delivery='urn:mpeg:dash:schema:mpd:2011'/>".toByteArray())))
            assertEquals(null, screenMediaDownload(delayedManifest, URI("$address/document.xml"), "application/xml", false, cache))
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun declaredCharacterSetsPreserveTextWithoutAllowingAnEncodedPlaylist() {
        val cache = kotlin.io.path.createTempDirectory("lemma-b36").toFile()
        try {
            val original = "Notes du cours d’été\n".toByteArray(Charset.forName("windows-1252"))
            val ordinary = screenMediaDownload(ByteArrayInputStream(original), URI("$address/notes.txt"),
                "text/plain; charset=\"windows-1252\"", false, cache)
            assertTrue(checkNotNull(ordinary).use { it.readBytes().contentEquals(original) })
            val wideText = "Notes du cours d’été".toByteArray(Charsets.UTF_16)
            val wide = screenMediaDownload(ByteArrayInputStream(wideText), URI("$address/notes.txt"),
                "text/plain", false, cache)
            assertTrue(checkNotNull(wide).use { it.readBytes().contentEquals(wideText) })
            val manifest = "<?xml version=\"1.0\"?><MPD/>".toByteArray(Charsets.UTF_16)
            assertEquals(null, screenMediaDownload(ByteArrayInputStream(manifest), URI("$address/document.xml"),
                "application/xml; charset=UTF-16", false, cache))
            val media = sequenceOf(File("testing/fixtures/b36"), File("../testing/fixtures/b36")).first(File::isDirectory)
            assertEquals(null, screenMediaDownload(File(media, "playlist.m3u8").inputStream(), URI("$address/attachment"),
                "text/plain; charset=UTF-16LE", false, cache))
            assertEquals(null, screenMediaDownload(File(media, "protected.mp4").inputStream(), URI("$address/attachment"),
                "text/plain; charset=ISO-8859-1", false, cache))
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun typeScriptAndTransportPacketsWithTheSameSuffixStayDistinct() {
        val cache = kotlin.io.path.createTempDirectory("lemma-b36").toFile()
        try {
            val uri = URI("$address/utils.ts")
            val script = "export const fixture = 1;\n"
            val checked = screenMediaDownload(ByteArrayInputStream(script.toByteArray()),
                uri, "application/typescript", false, cache)
            assertEquals(script, checkNotNull(checked).bufferedReader().use { it.readText() })
            val disguised = ByteArray(188 * 3) { 'x'.code.toByte() }.also {
                for (index in 0..2) it[index * 188] = 0x47
            }
            assertEquals(null, screenMediaDownload(ByteArrayInputStream(disguised), uri, "text/plain", false, cache))
        } finally {
            cache.deleteRecursively()
        }
    }
}
