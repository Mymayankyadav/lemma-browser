// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** One picture per PDF page. Draw the pixels, without copying names, coordinates or other EXIF tags. */
internal object ScannedPaper {
    const val MAX_PAGES = 10

    fun write(pages: List<File>, output: OutputStream) {
        require(pages.size in 1..MAX_PAGES)
        val document = PdfDocument()
        try {
            pages.forEachIndexed { index, file -> draw(document, index, file) }
            document.writeTo(output)
        } finally {
            document.close()
        }
    }

    private fun draw(document: PdfDocument, index: Int, file: File) {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, info)
        if (info.outWidth <= 0 || info.outHeight <= 0) throw IOException("Unreadable picture")
        var reduction = 1
        while (maxOf(info.outWidth, info.outHeight) / reduction > 1800) reduction *= 2
        val turn = ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
        val pixels = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = reduction })
            ?: throw IOException("Unreadable picture")
        try {
            val rotate = Matrix().apply {
                if (turn in setOf(2, 4, 5, 7)) postScale(-1f, 1f)
                postRotate(when (turn) {
                    3, 4 -> 180f
                    5, 8 -> -90f
                    6, 7 -> 90f
                    else -> 0f
                })
            }
            val bounds = RectF(0f, 0f, pixels.width.toFloat(), pixels.height.toFloat())
            rotate.mapRect(bounds)
            val landscape = bounds.width() > bounds.height()
            val w = if (landscape) 842 else 595
            val h = if (landscape) 595 else 842
            val page = document.startPage(PdfDocument.PageInfo.Builder(w, h, index + 1).create())
            try {
                val matrix = Matrix().apply {
                    setRectToRect(bounds, RectF(0f, 0f, w.toFloat(), h.toFloat()), Matrix.ScaleToFit.CENTER)
                    preConcat(rotate)
                }
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawBitmap(pixels, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            } finally {
                document.finishPage(page)
            }
        } finally {
            pixels.recycle()
        }
    }
}
