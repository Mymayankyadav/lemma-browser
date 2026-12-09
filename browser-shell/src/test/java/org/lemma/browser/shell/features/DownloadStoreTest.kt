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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicInteger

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

    @Test fun clearingHistoryKeepsLiveControlsWithoutRestoringTheRowWhenTheTransferEnds() {
        val file = temp.root.resolve("downloads")
        val store = DownloadStore(file)
        val older = record("older", 0)
        val paused = DownloadEntry(record("paused", 2).copy(state = DownloadState.PAUSED, bytesDownloaded = 100))
        val active = listOf(paused)
        store.add(DownloadEntry(older))
        store.add(paused)
        store.add(DownloadEntry(record("recent-completed", 3)))
        assertEquals(listOf("recent-completed", "paused", "older"), store.records(active).map { it.id })

        assertEquals(2, store.removeInRange(1, 3).count)
        assertEquals(listOf(older), DownloadStore(file).records())
        assertEquals(listOf(paused.record, older), store.records(active))

        val resumed = paused.record.copy(state = DownloadState.DOWNLOADING, bytesDownloaded = 150)
        assertFalse(store.update(paused, resumed))
        assertEquals(listOf(resumed, older), store.records(active))
        assertFalse(store.update(paused, resumed.copy(state = DownloadState.COMPLETE, bytesDownloaded = 200)))
        assertEquals(listOf(older), store.records(active))
        assertEquals(listOf(older), DownloadStore(file).records())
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
            sourceTitle = "The second gallery room", offlineLinkPending = true)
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

    @Test fun networkPauseClosesTheStreamAndVerifiesTheSavedPrefixBeforeAppending() {
        for (changed in listOf(false, true)) {
            val bytes = ByteArray(128 * 1024) { (it * 19).toByte() }
            val prefixSize = 8192
            val blocked = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val original = object : InputStream() {
                private var first = true
                override fun read(): Int = error("Use bulk reads")
                override fun read(target: ByteArray, offset: Int, length: Int): Int {
                    if (first) {
                        first = false
                        bytes.copyInto(target, offset, 0, prefixSize)
                        return prefixSize
                    }
                    blocked.countDown()
                    check(closed.await(5, TimeUnit.SECONDS))
                    throw IOException("Native channel cancelled")
                }
                override fun close() { closed.countDown() }
            }
            val partial = temp.newFile()
            val replays = AtomicInteger()
            val transfer = DownloadTransfer(DownloadEntry(record("replay-$changed", 0)), replayable = true)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val done = executor.submit {
                    partial.outputStream().use { output ->
                        transfer.copy(original, output, reopen = {
                            replays.incrementAndGet()
                            bytes.copyOf().apply { if (changed) this[0] = 77 }.inputStream()
                        }, savedPrefix = { partial.inputStream() }) { }
                    }
                }
                assertTrue(blocked.await(5, TimeUnit.SECONDS))
                assertTrue(transfer.pause())
                assertTrue("Pause releases the live Gecko-like producer", closed.await(5, TimeUnit.SECONDS))
                assertEquals(prefixSize.toLong(), transfer.bytes)
                assertTrue(transfer.resume())
                if (changed) {
                    assertTrue(assertThrows(ExecutionException::class.java) { done.get(5, TimeUnit.SECONDS) }.cause is IOException)
                    assertEquals(prefixSize.toLong(), partial.length())
                } else {
                    done.get(5, TimeUnit.SECONDS)
                    assertTrue(bytes.contentEquals(partial.readBytes()))
                }
                assertEquals(1, replays.get())
            } finally { executor.shutdownNow(); original.close() }
        }
    }

    @Test fun networkPauseBeforeCopyClosesTheOriginalResponseAndReplaysOnResume() {
        val bytes = byteArrayOf(23, 71)
        val closed = CountDownLatch(1)
        val original = unreadableResponse(closed)
        val transfer = DownloadTransfer(DownloadEntry(record("early-pause", 0)),
            replayable = true, initialInput = original)
        val worker = Executors.newSingleThreadExecutor()
        val replays = AtomicInteger()
        val output = ByteArrayOutputStream()
        try {
            assertTrue(transfer.pause())
            assertEquals("Pause closes the original response before copy starts", 0L, closed.count)
            val done = worker.submit {
                transfer.copy(original, output, reopen = {
                    replays.incrementAndGet()
                    ByteArrayInputStream(bytes)
                }, savedPrefix = { ByteArrayInputStream(output.toByteArray()) }) {}
            }
            assertThrows(TimeoutException::class.java) { done.get(200, TimeUnit.MILLISECONDS) }
            assertEquals(0, replays.get())
            assertTrue(transfer.resume())
            done.get(5, TimeUnit.SECONDS)
            assertEquals(1, replays.get())
            assertTrue(bytes.contentEquals(output.toByteArray()))
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun networkPauseDiscardsAResponseThatArrivesDuringPause() {
        val bytes = byteArrayOf(23, 71)
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        val staleClosed = CountDownLatch(1)
        val original = unreadableResponse(CountDownLatch(1))
        val transfer = DownloadTransfer(DownloadEntry(record("late-response", 0)),
            replayable = true, initialInput = original)
        val worker = Executors.newSingleThreadExecutor()
        val replays = AtomicInteger()
        val output = ByteArrayOutputStream()
        try {
            assertTrue(transfer.pause())
            assertTrue(transfer.resume())
            val done = worker.submit {
                transfer.copy(original, output, reopen = {
                    if (replays.incrementAndGet() == 1) {
                        opening.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        unreadableResponse(staleClosed)
                    } else ByteArrayInputStream(bytes)
                }, savedPrefix = { ByteArrayInputStream(output.toByteArray()) }) {}
            }
            assertTrue(opening.await(5, TimeUnit.SECONDS))
            assertTrue(transfer.pause())
            release.countDown()
            assertTrue("A response that races Pause is closed without waiting for Resume",
                staleClosed.await(5, TimeUnit.SECONDS))
            assertEquals(1, replays.get())
            assertTrue(transfer.resume())
            done.get(5, TimeUnit.SECONDS)
            assertEquals(2, replays.get())
            assertTrue(bytes.contentEquals(output.toByteArray()))
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun pdfProducerDrainsToDiskBeforeThePausableReaderStarts() {
        val directory = temp.newFolder()
        val bytes = ByteArray(256 * 1024) { (it * 7).toByte() }
        val drained = CountDownLatch(1)
        val source = object : java.io.ByteArrayInputStream(bytes) {
            override fun close() { super.close(); drained.countDown() }
        }
        val executor = Executors.newSingleThreadExecutor()
        val spool = DownloadSpool(directory, source, executor)
        try {
            assertTrue("An idle or paused consumer does not park the live PDF producer", drained.await(5, TimeUnit.SECONDS))
            assertTrue(bytes.contentEquals(spool.readBytes()))
        } finally { spool.close(); executor.shutdownNow() }
        assertTrue(directory.listFiles().isNullOrEmpty())
    }

    private fun unreadableResponse(closed: CountDownLatch) = object : InputStream() {
        override fun read(): Int = throw AssertionError("Read an invalidated response")
        override fun close() { closed.countDown() }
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
