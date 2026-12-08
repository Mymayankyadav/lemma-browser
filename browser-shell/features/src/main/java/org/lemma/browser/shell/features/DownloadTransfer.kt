// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Pausing retains the live response, including its Gecko authentication context. */
internal class DownloadTransfer(val entry: DownloadEntry, initialBytes: Long = 0) {
    private val lock = ReentrantLock()
    private val resumed = lock.newCondition()
    private var state = DownloadState.DOWNLOADING
    private var publishing = false
    private var input: InputStream? = null
    private var copied = initialBytes

    val bytes: Long get() = lock.withLock { copied }
    val cancelled: Boolean get() = lock.withLock { state == DownloadState.CANCELLED }

    fun pause(): Boolean = lock.withLock {
        if (publishing || state != DownloadState.DOWNLOADING) return false
        state = DownloadState.PAUSED
        true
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
            input
        }
        stream?.let(discard)
        return true
    }

    /** The caller owns both streams. Cancel also closes the bound input to unblock a reader. */
    fun copy(source: InputStream, destination: OutputStream, checkpoint: () -> Unit) {
        lock.withLock { input = source }
        try {
            val buffer = ByteArray(32 * 1024)
            while (true) {
                lock.withLock { awaitRunning() }
                val size = source.read(buffer)
                if (size < 0) return
                lock.withLock {
                    awaitRunning()
                    destination.write(buffer, 0, size)
                    copied += size
                }
                checkpoint()
            }
        } finally {
            lock.withLock { input = null }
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
