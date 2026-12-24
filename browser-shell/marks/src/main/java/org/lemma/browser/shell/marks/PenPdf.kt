// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/** A non-owning handle to one upload. Only a local page number leaves the text check. */
internal class PenPdf private constructor(private val file: File, private val bytes: Long, private val modified: Long) {
    fun same(selected: File?) = file === selected && file.isFile && file.length() == bytes && file.lastModified() == modified

    /** For the isolated actor only, never part of the guide projection. */
    fun proof(ticket: String, field: String) = JSONObject().put("ticket", ticket).put("id", field)
        .put("name", file.name).put("size", bytes).put("modified", modified)

    private fun <T> read(block: (PdfRenderer) -> T): T {
        check(same(file) && !Thread.currentThread().isInterrupted)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { pdf ->
                check(pdf.pageCount in 1..MAX_PAGES)
                val result = block(pdf)
                check(same(file))
                return result
            }
        }
    }

    fun shortPage(): Int? {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
        return read { pdf ->
            val counts = ArrayList<Int>(pdf.pageCount)
            for (index in 0 until pdf.pageCount) {
                check(!Thread.currentThread().isInterrupted)
                pdf.openPage(index).use { page ->
                    // Stop counting on this page at twenty. No extracted string or word list is retained.
                    val count = page.textContents.asSequence().flatMap { part -> word.findAll(part.text) }.take(20).count()
                    counts.add(count)
                }
                if (counts.last() < 20) break
            }
            GuidePen.shortPage(counts)
        }
    }

    fun preview(number: Int): Bitmap = read { pdf ->
        require(number in 1..pdf.pageCount)
        pdf.openPage(number - 1).use { page ->
            check(page.width > 0 && page.height > 0)
            val scale = minOf(1080f / page.width, 1440f / page.height)
            Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    companion object {
        private val word = Regex("[\\p{L}\\p{N}]+")
        private const val MAX_PAGES = 100
        fun open(file: File): PenPdf? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !file.isFile ||
                file.length() !in 1..64L * 1024 * 1024 || file.lastModified() <= 0) return null
            return PenPdf(file, file.length(), file.lastModified())
        }
    }
}
