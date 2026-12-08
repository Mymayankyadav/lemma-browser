// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor

/** Drain Gecko's live PDF producer immediately; pausing later reads retains only a local file. */
internal class DownloadSpool(private val directory: File, private val source: InputStream, executor: Executor) : InputStream() {
    private val lock = Any()
    private val ready = CountDownLatch(1)
    private var closed = false
    private var file: File? = null
    private var reader: InputStream? = null
    private var failure: Exception? = null

    init {
        executor.execute {
            var pending: File? = null
            try {
                if (synchronized(lock) { closed }) return@execute
                if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("Could not prepare PDF")
                val preparedFile = File.createTempFile("page-", ".pending", directory)
                pending = preparedFile
                source.use { input -> preparedFile.outputStream().use { input.copyTo(it, 32 * 1024) } }
                synchronized(lock) {
                    if (closed) preparedFile.delete() else file = preparedFile
                }
            } catch (error: Exception) {
                synchronized(lock) { failure = error }
                pending?.delete()
            } finally { ready.countDown() }
        }
    }

    private fun prepared(): InputStream {
        try { ready.await() } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("PDF preparation interrupted", error)
        }
        return synchronized(lock) {
            if (closed) throw IOException("PDF stream closed")
            failure?.let { throw IOException("Could not prepare PDF", it) }
            reader ?: checkNotNull(file).inputStream().also { reader = it }
        }
    }

    override fun read(): Int = prepared().read()
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = prepared().read(buffer, offset, length)

    override fun close() {
        val current = synchronized(lock) {
            if (closed) return
            closed = true
            reader.also { reader = null }
        }
        try { source.close() } finally {
            try { current?.close() } finally {
                synchronized(lock) { file?.delete() }
                ready.countDown()
            }
        }
    }
}
