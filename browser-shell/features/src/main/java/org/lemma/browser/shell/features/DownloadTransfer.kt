// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Network Pause closes Gecko's unbounded response queue; Resume verifies the retained prefix. */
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

    fun pause(discard: (InputStream) -> Unit = { it.close() }): Boolean {
        val stream = lock.withLock {
            if (publishing || state != DownloadState.DOWNLOADING) return false
            state = DownloadState.PAUSED
            if (replayable) {
                generation++
                input.also { input = null }
            } else null
        }
        stream?.let(discard)
        return true
    }

    fun resume(): Boolean = lock.withLock {
        if (state != DownloadState.PAUSED) return false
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

    fun copy(initial: InputStream, destination: OutputStream, reopen: ((Long) -> InputStream)? = null,
        savedPrefix: (() -> InputStream)? = null, initialGeneration: Long = 0L, checkpoint: () -> Unit,
    ) {
        var source = initial
        var attempt = initialGeneration
        try {
            if (!bindSource(source, attempt)) runCatching { source.close() }
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val current = awaitRunningGeneration()
                try {
                    if (current != attempt) {
                        runCatching { source.close() }
                        attempt = current
                        source = checkNotNull(reopen) { "Download cannot be replayed" }.invoke(attempt)
                        if (!bindSource(source, attempt)) {
                            runCatching { source.close() }
                            continue
                        }
                        destination.flush()
                        checkAttempt(attempt)
                        checkNotNull(savedPrefix).invoke().use { prefix -> verifyPrefix(source, prefix, bytes, attempt) }
                    }
                    checkAttempt(attempt)
                    val size = source.read(buffer)
                    val written = lock.withLock {
                        awaitRunning()
                        if (generation != attempt) false else {
                            if (size < 0) return
                            destination.write(buffer, 0, size)
                            copied += size
                            true
                        }
                    }
                    if (written) checkpoint()
                } catch (error: IOException) {
                    if (!isObsolete(attempt)) throw error
                }
            }
        } finally {
            lock.withLock { input = null }
            source.close()
        }
    }

    private fun checkAttempt(attempt: Long) = lock.withLock {
        awaitRunning()
        if (generation != attempt) throw IOException("Download was paused")
    }

    private fun verifyPrefix(source: InputStream, prefix: InputStream, count: Long, attempt: Long) {
        val incoming = ByteArray(32 * 1024)
        val saved = ByteArray(incoming.size)
        var remaining = count
        while (remaining > 0) {
            checkAttempt(attempt)
            val length = source.read(incoming, 0, minOf(incoming.size.toLong(), remaining).toInt())
            if (length < 0) throw IOException("The resumed file is shorter than the saved prefix")
            if (length == 0) continue
            var read = 0
            while (read < length) {
                val size = prefix.read(saved, read, length - read)
                if (size <= 0) throw IOException("The saved prefix is unavailable")
                read += size
            }
            if ((0 until length).any { incoming[it] != saved[it] }) throw IOException("The source file changed")
            remaining -= length
        }
    }

    fun beginPublishing() = lock.withLock {
        awaitRunning()
        publishing = true
    }

    private fun awaitRunning() {
        while (state == DownloadState.PAUSED) resumed.await()
        if (state == DownloadState.CANCELLED) throw DownloadCancelled()
    }
}

internal class DownloadCancelled : IOException("Download cancelled")
