// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import java.io.InterruptedIOException
import java.io.OutputStream

/** Android PDF canvas units are points. Keep text selectable and break at measured line boundaries. */
internal class ArticlePdf(private val options: PrintOptions) {
    private val width = options.paper.width
    private val height = options.paper.height
    private val inset = 42
    private val bottom = height - inset
    private val column = width - 2 * inset
    private val pdf = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var y = inset
    private var pages = 0

    fun write(article: PrintArticle, output: OutputStream) {
        try {
            if (article.title.isNotBlank()) words(article.title, true)
            for (part in article.body(options)) {
                checkActive()
                when (part) {
                    is PrintPart.Words -> words(part.text, false)
                    is PrintPart.Picture -> picture(part.jpeg)
                }
            }
            endPage()
            checkActive()
            pdf.writeTo(output)
        } finally {
            try { endPage() } finally { pdf.close() }
        }
    }

    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    private fun canvas(): Canvas {
        checkActive()
        if (page == null) {
            check(pages < 256)
            page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, ++pages).create())
        }
        return checkNotNull(page).canvas
    }

    private fun endPage() {
        val old = page ?: return
        page = null
        pdf.finishPage(old)
        y = inset
    }

    private fun words(text: String, title: Boolean) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            typeface = if (title) Typeface.DEFAULT_BOLD else Typeface.SERIF
            textSize = if (title) 18f else 12f
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, column)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setIncludePad(false)
            .setLineSpacing(2f, 1.1f).build()
        var first = 0
        while (first < layout.lineCount) {
            checkActive()
            val top = layout.getLineTop(first)
            var last = first
            while (last < layout.lineCount && y + layout.getLineBottom(last) - top <= bottom) last++
            if (last == first) {
                check(page != null)
                endPage()
                continue
            }
            val used = layout.getLineBottom(last - 1) - top
            val canvas = canvas()
            val save = canvas.save()
            try {
                canvas.clipRect(inset, y, width - inset, y + used)
                canvas.translate(inset.toFloat(), (y - top).toFloat())
                layout.draw(canvas)
            } finally { canvas.restoreToCount(save) }
            y += used
            first = last
            if (first < layout.lineCount) endPage()
        }
        y += if (title) 14 else 8
    }

    private fun picture(encoded: String) {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..960 && bounds.outHeight in 1..960)
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            val scale = minOf(1f, column.toFloat() / image.width, (bottom - inset).toFloat() / image.height)
            val w = image.width * scale
            val h = image.height * scale
            if (y + h > bottom) endPage()
            val x = (width - w) / 2
            val area = RectF(x, y.toFloat(), x + w, y + h)
            canvas().drawBitmap(image, null, area, Paint(Paint.FILTER_BITMAP_FLAG))
            y = kotlin.math.ceil(area.bottom).toInt() + 8
        } finally { image.recycle() }
    }
}
