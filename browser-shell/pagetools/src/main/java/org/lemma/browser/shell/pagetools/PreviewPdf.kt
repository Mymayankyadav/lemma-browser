// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import kotlin.math.roundToInt

/** The preview and owner action share the exact bytes. Unlink the blank file before writing anything. */
internal class PreviewPdf private constructor(
    private val file: ParcelFileDescriptor, private val renderer: PdfRenderer,
) : AutoCloseable {
    val count: Int = renderer.pageCount
    private var closed = false

    @Synchronized fun preview(index: Int, width: Int, height: Int): Bitmap? {
        if (closed || index !in 0 until count) return null
        renderer.openPage(index).use { page ->
            val scale = minOf(width.toFloat() / page.width, height.toFloat() / page.height)
            val target = Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            target.eraseColor(Color.WHITE)
            page.render(target, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return target
        }
    }

    @Synchronized fun take(): InputStream {
        check(!closed)
        closed = true
        try {
            renderer.close()
            Os.lseek(file.fileDescriptor, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.AutoCloseInputStream(file)
        } catch (error: Exception) {
            file.close()
            throw error
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        try { renderer.close() } finally { file.close() }
    }

    companion object {
        fun make(directory: File, write: (OutputStream) -> Unit): PreviewPdf {
            val blank = File.createTempFile("print", ".tmp", directory)
            val handle = try { ParcelFileDescriptor.open(blank, ParcelFileDescriptor.MODE_READ_WRITE) }
            catch (error: Exception) { blank.delete(); throw error }
            try {
                check(blank.delete())
                ParcelFileDescriptor.AutoCloseOutputStream(handle.dup()).use { output -> write(output) }
                Os.lseek(handle.fileDescriptor, 0, OsConstants.SEEK_SET)
                val copy = handle.dup()
                val renderer = try { PdfRenderer(copy) } catch (error: Exception) { copy.close(); throw error }
                if (renderer.pageCount !in 1..1024) { renderer.close(); error("Unsupported page count") }
                return PreviewPdf(handle, renderer)
            } catch (error: Exception) {
                handle.close()
                throw error
            }
        }

        fun original(directory: File, input: InputStream): PreviewPdf = input.use {
            make(directory) { output ->
                val buffer = ByteArray(32768)
                var total = 0L
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    check(total <= 64L * 1024 * 1024)
                    output.write(buffer, 0, read)
                }
            }
        }
    }
}
