// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

class DownloadWifiTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyMoreThanOneHundredMegabytesWaitsAndNowIsOnlyForThisTransfer() {
        val first = DownloadWifiRule(true)
        val second = DownloadWifiRule(true)
        assertFalse(first.needsWifi(100_000_000))
        assertTrue(first.needsWifi(101_000_000))
        assertFalse(first.needsWifi(null))
        assertFalse(first.needsWifi(null, 100_000_000))
        assertTrue(first.needsWifi(null, 100_000_001))
        assertFalse(DownloadWifiRule(false).needsWifi(220_000_000))
        assertTrue(first.now())
        assertFalse(first.now())
        assertFalse(first.needsWifi(220_000_000))
        assertTrue(second.needsWifi(220_000_000))
    }

    @Test fun aOneUseResponseWaitsWithoutReadingOrReplayingThenContinues() {
        val reads = AtomicInteger()
        val closed = AtomicInteger()
        val expected = byteArrayOf(3, 4, 5)
        val input = object : ByteArrayInputStream(expected) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reads.incrementAndGet()
                return super.read(buffer, offset, length)
            }
            override fun close() { closed.incrementAndGet(); super.close() }
        }
        val transfer = DownloadTransfer(entry(), initialInput = input)
        assertTrue(transfer.waitForWifi())
        assertFalse(transfer.resume()) // Resume is not consent to use a metered connection.
        val executor = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val output = ByteArrayOutputStream()
        try {
            val copied = executor.submit<Unit> {
                started.countDown()
                transfer.copy(DownloadCopyInput(input, 3), { output }, checkpoint = {})
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { copied.get(100, TimeUnit.MILLISECONDS) }
            assertEquals(0, reads.get())
            assertEquals(0, closed.get())
            assertTrue(transfer.wifiAvailable())
            copied.get(2, TimeUnit.SECONDS)
            assertArrayEquals(expected, output.toByteArray())
            assertEquals(1, closed.get())
        } finally {
            transfer.cancel(InputStream::close)
            executor.shutdownNow()
        }
    }

    @Test fun aRepeatableResponseReleasesItsProducerAndUsesOnlyTheApprovedReopen() {
        val closed = AtomicInteger()
        val input = object : InputStream() {
            override fun read(): Int = error("The retired response must not be read")
            override fun close() { closed.incrementAndGet() }
        }
        val transfer = DownloadTransfer(entry(), replayable = true, initialInput = input)
        assertTrue(transfer.waitForWifi())
        assertEquals(1, closed.get())
        assertEquals(DownloadState.WAITING_WIFI, transfer.currentState)
        assertTrue(transfer.wifiAvailable())
        val opens = AtomicInteger()
        val output = ByteArrayOutputStream()
        transfer.copy(DownloadCopyInput(input, 3), { output }, reopen = { generation, offset, _ ->
            assertEquals(1L, generation)
            assertEquals(0L, offset)
            opens.incrementAndGet()
            DownloadCopyInput(ByteArrayInputStream(byteArrayOf(7, 8, 9)), 3)
        }, checkpoint = {})
        assertEquals(1, opens.get())
        assertArrayEquals(byteArrayOf(7, 8, 9), output.toByteArray())
    }

    @Test fun wifiDoesNotUndoAnOwnersManualPauseAndResumeDoesNotOverrideTheMeteredRule() {
        val transfer = DownloadTransfer(entry(), replayable = true)
        assertTrue(transfer.pause())
        assertFalse(transfer.wifiAvailable())
        assertEquals(DownloadState.PAUSED, transfer.currentState)
        assertTrue(transfer.resume(waitForWifi = true))
        assertEquals(DownloadState.WAITING_WIFI, transfer.currentState)
        assertFalse(transfer.resume())
        assertTrue(transfer.wifiAvailable())
        assertEquals(DownloadState.DOWNLOADING, transfer.currentState)
    }

    @Test fun cancellingAWaitingOneUseResponseClosesItAndWakesItsWorker() {
        val closed = AtomicInteger()
        val input = object : InputStream() {
            override fun read(): Int = error("Cancelled waiting response must not be read")
            override fun close() { closed.incrementAndGet() }
        }
        val transfer = DownloadTransfer(entry(), initialInput = input)
        transfer.waitForWifi()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val copied = executor.submit<Unit> {
                transfer.copy(DownloadCopyInput(input, null), { ByteArrayOutputStream() }, checkpoint = {})
            }
            assertTrue(transfer.cancel(InputStream::close))
            val failure = assertThrows(ExecutionException::class.java) { copied.get(2, TimeUnit.SECONDS) }
            assertTrue(failure.cause is DownloadCancelled)
            assertTrue(closed.get() >= 1)
            assertFalse(transfer.wifiAvailable())
        } finally { executor.shutdownNow() }
    }

    @Test fun waitingStatePersistsAndItsLiveControlsSurviveClearingTheHistoryList() {
        val file = temp.root.resolve("downloads")
        val store = DownloadStore(file)
        val waiting = entry().also { it.record = it.record.copy(state = DownloadState.WAITING_WIFI) }
        store.add(waiting)
        assertEquals(DownloadState.WAITING_WIFI, DownloadStore(file).records().single().state)
        store.remove(waiting.record.id)
        assertTrue(store.records().isEmpty())
        assertEquals(DownloadState.WAITING_WIFI, store.records(listOf(waiting)).single().state)
    }

    private fun entry() = DownloadEntry(DownloadRecord("waiting", "fixture.bin", "application/octet-stream",
        "fixture.example.invalid", 1, 0, 101_000_000, DownloadState.DOWNLOADING,
        "https://fixture.example.invalid/download", "https://fixture.example.invalid/download", null))
}
