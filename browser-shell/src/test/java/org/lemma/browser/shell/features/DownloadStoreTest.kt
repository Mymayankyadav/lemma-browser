// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class DownloadStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun browserBlobRetryRetainsItsSafeOriginAndRejectsNonWebSources() {
        val source = "blob:https://fixture.example.invalid/1234-5678"
        assertEquals(source, retryDownloadAddress(source))
        assertTrue(record("blob", 0).copy(state = DownloadState.FAILED, retryAddress = retryDownloadAddress(source)).canRetry)
        assertNull(retryDownloadAddress("blob:file:///private/download"))
        assertNull(retryDownloadAddress("javascript:alert(1)"))
        assertNull(retryDownloadAddress("blob:https://user:secret@fixture.example.invalid/token"))
        assertEquals("https://fixture.example.invalid:443", downloadOrigin(source))
        assertEquals("http://fixture.example.invalid:8000", downloadOrigin("http://fixture.example.invalid:8000/a"))
    }

    @Test fun rangeUsesBothMillisecondBoundariesAndPersistsTheRemoval() {
        val file = temp.root.resolve("downloads")
        val store = DownloadStore(file)
        val now = 2 * 60 * 60_000L
        val oneHourAgo = now - 60 * 60_000L
        val records = listOf(
            record("outside-before", oneHourAgo - 1),
            record("exact-start", oneHourAgo),
            record("exact-end", now),
            record("outside-after", now + 1),
        )
        records.forEach { store.add(DownloadEntry(it)) }

        val removed = store.removeInRange(oneHourAgo, now)
        assertEquals(2, removed.count)
        assertEquals(listOf("outside-after", "outside-before"), DownloadStore(file).records().map { it.id })

        store.restore(removed)
        assertEquals(records.reversed(), DownloadStore(file).records())
    }

    @Test fun undoRestoresTheLatestStateOfATransferRemovedFromTheList() {
        val file = temp.root.resolve("downloads")
        val store = DownloadStore(file)
        val entry = DownloadEntry(record("active", 2).copy(state = DownloadState.PAUSED, bytesDownloaded = 100))
        store.add(entry)
        val removed = store.removeInRange(0, 2)
        val completed = entry.record.copy(state = DownloadState.COMPLETE, bytesDownloaded = 200)

        assertFalse(store.update(entry, completed))
        assertTrue(DownloadStore(file).records().isEmpty())

        store.restore(removed)
        assertEquals(listOf(completed), DownloadStore(file).records())
        store.remove("active")
        store.restore(removed)
        assertTrue(DownloadStore(file).records().isEmpty())
    }

    @Test fun determinesFileCategoriesAndRiskFromBothNamesAndMimeTypes() {
        val example = record("file", 0)
        assertEquals(DownloadCategory.DOCUMENTS, example.copy(name = "letter.DOCX").category)
        assertEquals(DownloadCategory.IMAGES, example.copy(name = "portrait.HEIC").category)
        assertEquals(DownloadCategory.VIDEO, example.copy(mimeType = "video/webm").category)
        assertEquals(DownloadCategory.AUDIO, example.copy(name = "sound.ogg").category)
        assertEquals(DownloadCategory.OTHER, example.copy(name = "archive.zip").category)
        assertEquals(DownloadRisk.APK, example.copy(name = "reader.apk", mimeType = "application/pdf").risk)
        assertEquals(DownloadRisk.APK, example.copy(mimeType = "application/vnd.android.package-archive").risk)
        assertEquals(DownloadRisk.SCRIPT, example.copy(name = "setup.ps1").risk)
        assertEquals(DownloadRisk.SCRIPT, example.copy(mimeType = "TEXT/JAVASCRIPT; charset=utf-8").risk)
        assertEquals(DownloadRisk.SCRIPT, example.copy(name = downloadFileName("a".repeat(180) + ".sh")).risk)
        assertEquals(DownloadRisk.SCRIPT, example.copy(declaredRisk = DownloadRisk.SCRIPT).risk)
        assertNull(example.copy(name = "setup.js.txt").risk)
        assertTrue(example.copy(name = "offline.PDF").isPdf)
    }

    @Test fun generatedPdfKeepsItsSourceAndPendingPublicationAcrossReloads() {
        val file = temp.root.resolve("downloads")
        val before = record("generated", 17).copy(state = DownloadState.FAILED,
            sourceAddress = "https://museum.example.invalid/view?room=2#second", retryAddress = null,
            generatedPdf = true, readyToPublish = true, fileIdentity = "device:inode|modified|200",
            sourceTitle = "The second gallery room")
        DownloadStore(file).add(DownloadEntry(before))

        val after = DownloadStore(file).records().single()
        assertEquals(before, after)
        assertTrue(after.canRetry)
        assertTrue(after.matchesSource("https://museum.example.invalid/view?room=2#second"))
        assertFalse(after.matchesSource("https://museum.example.invalid/view?room=2#first"))
        assertFalse(after.matchesSource("https://museum.example.invalid/view?room=2"))
        assertFalse(after.matchesSource("https://museum.example.invalid/view?room=3"))
    }

    @Test fun pauseStopsWritingEvenWhenMoreBytesBecomeAvailable() {
        val row = record("flow", 0).copy(state = DownloadState.DOWNLOADING, bytesDownloaded = 0)
        val transfer = DownloadTransfer(DownloadEntry(row))
        val readingNextChunk = CountDownLatch(1)
        val releaseNextChunk = CountDownLatch(1)
        val nextChunkIssued = CountDownLatch(1)
        val input = object : InputStream() {
            private var chunk = 0
            override fun read(): Int = error("Use bulk reads")
            override fun read(target: ByteArray, offset: Int, length: Int): Int = when (chunk++) {
                0 -> {
                    target[offset] = 23
                    1
                }
                1 -> {
                    readingNextChunk.countDown()
                    check(releaseNextChunk.await(5, TimeUnit.SECONDS))
                    target[offset] = 71
                    nextChunkIssued.countDown()
                    1
                }
                else -> -1
            }
        }
        val worker = Executors.newSingleThreadExecutor()
        val output = ByteArrayOutputStream()
        try {
            val done = worker.submit { transfer.copy(input, output) {} }
            assertTrue(readingNextChunk.await(5, TimeUnit.SECONDS))
            assertTrue(transfer.pause())
            releaseNextChunk.countDown()
            assertTrue(nextChunkIssued.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { done.get(200, TimeUnit.MILLISECONDS) }
            assertEquals(1L, transfer.bytes)
            assertTrue(transfer.resume())
            done.get(5, TimeUnit.SECONDS)
            assertEquals(listOf<Byte>(23, 71), output.toByteArray().toList())
        } finally {
            worker.shutdownNow()
        }
    }

    private fun record(id: String, time: Long) = DownloadRecord(
        id = id,
        name = "fixture.bin",
        mimeType = "application/octet-stream",
        sourceHost = "fixture.example.invalid",
        createdAtMillis = time,
        bytesDownloaded = 200,
        totalBytes = 200,
        state = DownloadState.COMPLETE,
        sourceAddress = "https://fixture.example.invalid/download",
        retryAddress = null,
        location = "content://media/external/downloads/1",
    )
}
