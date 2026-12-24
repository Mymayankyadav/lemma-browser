// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Network Pause releases Gecko's producer before waiting for the next request. */
internal class DownloadTransfer(
    val entry: DownloadEntry,
    initialBytes: Long = 0,
    private val replayable: Boolean = false,
    initialInput: InputStream? = null,
) {
    private val lock = ReentrantLock()
    private val resumed = lock.newCondition()
    private var state = DownloadState.DOWNLOADING
    private var publishing = false
    // The response can already be producing bytes before the copy worker starts.
    private var input = initialInput
    private var copied = initialBytes
    private var generation = 0L

    val bytes: Long get() = lock.withLock { copied }
    val cancelled: Boolean get() = lock.withLock { state == DownloadState.CANCELLED }
    val currentState: DownloadState get() = lock.withLock { state }

    fun pause(discard: (InputStream) -> Unit = { it.close() }): Boolean {
        val stream = lock.withLock {
            if (!replayable || publishing || state != DownloadState.DOWNLOADING) return false
            state = DownloadState.PAUSED
            generation++
            input.also { input = null }
        }
        stream?.let(discard)
        return true
    }

    fun resume(waitForWifi: Boolean = false): Boolean = lock.withLock {
        if (state != DownloadState.PAUSED) return false
        state = if (waitForWifi) DownloadState.WAITING_WIFI else DownloadState.DOWNLOADING
        if (!waitForWifi) resumed.signalAll()
        true
    }

    /** A repeatable GET releases its producer. A one-use response is retained, never replayed. */
    fun waitForWifi(discard: (InputStream) -> Unit = { it.close() }): Boolean {
        val stream = lock.withLock {
            if (publishing || state != DownloadState.DOWNLOADING) return false
            state = DownloadState.WAITING_WIFI
            if (replayable) {
                generation++
                input.also { input = null }
            } else null
        }
        stream?.let(discard)
        return true
    }

    fun wifiAvailable(): Boolean = lock.withLock {
        if (state != DownloadState.WAITING_WIFI) return false
        state = DownloadState.DOWNLOADING
        resumed.signalAll()
        true
    }

    fun cancel(discard: (InputStream) -> Unit): Boolean {
        val stream = lock.withLock {
            if (publishing || state == DownloadState.CANCELLED) return false
            state = DownloadState.CANCELLED
            resumed.signalAll()
            input.also { input = null }
        }
        stream?.let(discard)
        return true
    }

    fun awaitRunningGeneration(): Long = lock.withLock {
        awaitRunning()
        generation
    }

    fun isObsolete(attempt: Long): Boolean = lock.withLock {
        state == DownloadState.CANCELLED || generation != attempt
    }

    /** Bind only a response from the current generation. The caller closes any rejected stream. */
    fun bindSource(source: InputStream, attempt: Long): Boolean = lock.withLock {
        if (state == DownloadState.CANCELLED || generation != attempt) return false
        input = source
        true
    }

    fun copy(
        initial: DownloadCopyInput,
        openOutput: (offset: Long) -> OutputStream,
        reopen: ((attempt: Long, offset: Long, range: DownloadRange?) -> DownloadCopyInput)? = null,
        initialGeneration: Long = 0L,
        resumedWith: (attempt: Long, response: DownloadCopyInput) -> Unit = { _, _ -> },
        outputClosed: () -> Unit = {},
        checkpoint: () -> Unit,
    ) {
        var response = initial
        var range = initial.range
        var attempt = initialGeneration
        try {
            if (!bindSource(response.body, attempt)) runCatching { response.body.close() }
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val current = awaitRunningGeneration()
                try {
                    if (current != attempt) {
                        runCatching { response.body.close() }
                        attempt = current
                        response = checkNotNull(reopen).invoke(attempt, bytes, range)
                        if (!bindSource(response.body, attempt)) {
                            runCatching { response.body.close() }
                            continue
                        }
                    }
                    val output = lock.withLock {
                        checkAttempt(attempt)
                        outputOperation { openOutput(if (response.append) copied else 0) }.also {
                            if (!response.append) copied = 0
                            range = response.range
                        }
                    }
                    try {
                        if (attempt != initialGeneration) resumedWith(attempt, response)
                        while (true) {
                            lock.withLock { checkAttempt(attempt) }
                            val size = response.body.read(buffer)
                            lock.withLock {
                                checkAttempt(attempt)
                                if (size < 0) {
                                    if (response.totalBytes != null && response.totalBytes != copied) {
                                        throw IOException("Incomplete download")
                                    }
                                    return
                                }
                                outputOperation { output.write(buffer, 0, size) }
                                copied += size
                            }
                            checkpoint()
                        }
                    } finally {
                        outputOperation { output.close() }
                        outputClosed()
                    }
                } catch (error: IOException) {
                    if (error is DownloadOutputFailure || !isObsolete(attempt)) throw error
                }
            }
        } finally {
            lock.withLock { input = null }
            response.body.close()
        }
    }

    // An obsolete producer can fail as it closes. A destination failure can leave
    // the actual file longer than the recorded offset, so it must end the transfer.
    private fun <T> outputOperation(operation: () -> T): T =
        try {
            operation()
        } catch (error: IOException) {
            throw DownloadOutputFailure(error)
        }

    private fun checkAttempt(attempt: Long) {
        if (state == DownloadState.CANCELLED) throw DownloadCancelled()
        if (generation != attempt) throw IOException("Download was paused")
        awaitRunning()
        if (generation != attempt) throw IOException("Download was paused")
    }

    fun beginPublishing() = lock.withLock {
        awaitRunning()
        publishing = true
    }

    private fun awaitRunning() {
        while (state == DownloadState.PAUSED || state == DownloadState.WAITING_WIFI) resumed.await()
        if (state == DownloadState.CANCELLED) throw DownloadCancelled()
    }
}

internal data class DownloadCopyInput(
    val body: InputStream,
    val totalBytes: Long?,
    val range: DownloadRange? = null,
    val append: Boolean = false,
    val sourceHost: String? = null,
)

internal class DownloadCancelled : IOException("Download cancelled")
private class DownloadOutputFailure(cause: IOException) : IOException("Could not write the download", cause)
