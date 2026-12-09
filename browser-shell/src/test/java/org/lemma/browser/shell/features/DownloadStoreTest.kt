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
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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

    @Test fun singleUseTransferRejectsPauseAndCanCloseBeforeCopyStarts() {
        val closed = CountDownLatch(1)
        val source = unreadableResponse(closed)
        val transfer = DownloadTransfer(DownloadEntry(record("one-use", 0)), initialInput = source)
        assertFalse(transfer.pause())
        assertFalse(transfer.resume())
        assertEquals(1L, closed.count)
        assertTrue(transfer.cancel(InputStream::close))
        assertEquals(0L, closed.count)
    }

    @Test fun networkPauseClosesTheStreamAndResumeCanAppendOrReplaceTheRetainedBytes() {
        for (append in listOf(true, false)) {
            val bytes = ByteArray(128 * 1024) { (it * 19).toByte() }
            val expected = bytes.copyOf().apply { if (!append) this[0] = 77 }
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
            val transfer = DownloadTransfer(DownloadEntry(record("replay-$append", 0)), replayable = true)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val done = executor.submit {
                    transfer.copy(DownloadCopyInput(original, bytes.size.toLong()),
                        { offset -> FileOutputStream(partial, offset > 0) }, reopen = { _, offset, _ ->
                            assertEquals(prefixSize.toLong(), offset)
                            replays.incrementAndGet()
                            val resumed = if (append) expected.copyOfRange(prefixSize, expected.size) else expected
                            DownloadCopyInput(resumed.inputStream(), expected.size.toLong(), append = append)
                        },
                    ) {}
                }
                assertTrue(blocked.await(5, TimeUnit.SECONDS))
                assertTrue(transfer.pause())
                assertTrue("Pause releases the live Gecko-like producer", closed.await(5, TimeUnit.SECONDS))
                assertEquals(prefixSize.toLong(), transfer.bytes)
                assertTrue(transfer.resume())
                done.get(5, TimeUnit.SECONDS)
                assertTrue(expected.contentEquals(partial.readBytes()))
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
                transfer.copy(DownloadCopyInput(original, bytes.size.toLong()), { output }, reopen = { _, _, _ ->
                    replays.incrementAndGet()
                    DownloadCopyInput(ByteArrayInputStream(bytes), bytes.size.toLong())
                }) {}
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

    @Test fun aDestinationFailureDuringPauseCannotBeFollowedByARangeAppend() {
        val source = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
            override fun read(target: ByteArray, offset: Int, length: Int) =
                super.read(target, offset, minOf(2, length))
        }
        val output = ByteArrayOutputStream()
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val writer = object : OutputStream() {
            override fun write(value: Int) = error("Use bulk writes")
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                output.write(buffer, offset, length)
                if (output.size() > 2) throw IOException("Write failed after adding part of the response")
            }
            override fun close() {
                closing.countDown()
                check(allowClose.await(5, TimeUnit.SECONDS))
            }
        }
        val transfer = DownloadTransfer(DownloadEntry(record("write-failure", 0)), replayable = true, initialInput = source)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val done = worker.submit {
                transfer.copy(DownloadCopyInput(source, 3), { writer },
                    reopen = { _, _, _ -> throw AssertionError("Reopened after a destination failure") }) {}
            }
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            assertTrue(transfer.pause())
            assertEquals(2L, transfer.bytes)
            assertEquals(3, output.size())
            allowClose.countDown()
            val failure = assertThrows(ExecutionException::class.java) { done.get(5, TimeUnit.SECONDS) }
            assertEquals("Could not write the download", failure.cause?.message)
        } finally {
            allowClose.countDown()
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
                transfer.copy(DownloadCopyInput(original, bytes.size.toLong()), { output }, reopen = { _, _, _ ->
                    val response = if (replays.incrementAndGet() == 1) {
                        opening.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        unreadableResponse(staleClosed)
                    } else ByteArrayInputStream(bytes)
                    DownloadCopyInput(response, bytes.size.toLong())
                }) {}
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

    @Test fun onlyACompleteValidatedByteSuffixCanBeAppended() {
        val address = "https://fixture.example.invalid/file"
        val headers = mapOf("Accept-Ranges" to "bytes", "ETag" to "\"fixture-v1\"")
        val range = checkNotNull(DownloadRange.from(address, address, headers, 100))
        assertEquals("bytes=12-", range.request(12)["Range"])
        assertEquals("\"fixture-v1\"", range.request(12)["If-Range"])
        assertTrue(range.request(0).isEmpty())
        assertTrue(range.request(100).isEmpty())
        val suffix = mapOf("Content-Range" to "bytes 12-99/100")
        assertEquals(100L, range.responseSize(address, 12, suffix, 88))
        assertNull(range.responseSize(address, 12, suffix, 87))
        assertNull(range.responseSize(address, 13, suffix, 88))
        assertNull(range.responseSize(address, 12, suffix + ("ETag" to "\"fixture-v2\""), 88))
        assertNull(range.responseSize(address, 12, suffix + ("Content-Encoding" to "gzip"), 88))
        assertNull(range.responseSize(address, 12, mapOf("Content-Range" to "bytes 12-98/100"), 87))
    }

    @Test fun aRedirectedRepresentationCannotUseItsValidatorAtTheReplayAddress() {
        val target = "https://fixture.example.invalid/file"
        val redirected = "https://fixture.example.invalid/other"
        val headers = mapOf("Accept-Ranges" to "bytes", "ETag" to "\"same-tag\"")
        assertNull(DownloadRange.from(redirected, target, headers, 100))
        val range = checkNotNull(DownloadRange.from(target, target, headers, 100))
        val suffix = headers + ("Content-Range" to "bytes 12-99/100")
        assertNull(range.responseSize(redirected, 12, suffix, 88))
        assertEquals(100L, range.responseSize(target, 12, suffix, 88))
    }

    @Test fun rangeRequestsUseOnlySafeValidatorsForTheStoredRepresentation() {
        val address = "https://fixture.example.invalid/file"
        val modified = "Wed, 21 Oct 2015 07:28:00 GMT"
        val headers = mapOf("Accept-Ranges" to "bytes", "Last-Modified" to modified,
            "Date" to "Wed, 21 Oct 2015 07:29:00 GMT")
        fun rangeFor(response: Map<String, String>) = DownloadRange.from(address, address, response, null)
        assertEquals(modified, rangeFor(headers)?.request(23)?.get("If-Range"))
        assertNull(rangeFor(headers - "Accept-Ranges"))
        assertNull(rangeFor(headers - "Date"))
        assertNull(rangeFor(headers + ("Date" to "Wed, 21 Oct 2015 07:28:59 GMT")))
        assertNull(rangeFor(headers + ("Accept-Ranges" to "none")))
        assertNull(rangeFor(headers + ("ETag" to "W/\"fixture\"")))
        assertNull(rangeFor(headers + ("ETag" to "\"bad\r\nvalue\"")))
        assertNull(rangeFor(headers + ("Content-Encoding" to "gzip")))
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
