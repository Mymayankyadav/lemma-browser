// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.CompanionPixels
import java.io.File
import kotlin.math.roundToInt

internal object CompanionFiles {
    fun prepare(context: Context, tab: CompanionTab, uri: Uri, slots: Int): List<CaptureDraft> {
        if (uri.scheme != "content" || slots <= 0) throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
        val file = File.createTempFile("companion-", ".picker", context.cacheDir)
        try {
            val source = context.contentResolver
            val mime = source.getType(uri) ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
            if (mime != "application/pdf" && !mime.startsWith("image/")) throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
            source.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(16_384)
                    var remaining = MAX_FILE_BYTES
                    while (true) {
                        val size = input.read(buffer)
                        if (size == -1) break
                        remaining -= size
                        if (remaining < 0) throw CaptureRefused(CaptureRefusal.LIMIT)
                        output.write(buffer, 0, size)
                    }
                }
            } ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
            return if (mime == "application/pdf") pdf(file, tab, slots)
                else listOf(CaptureDraft(tab, CaptureKind.FILE, safeTitle = "Photo", jpeg = image(file)))
        } finally {
            file.delete()
        }
    }

    // OS-L46 accepts JPEG attachments. Each page is a separate file capture in the same turn.
    private fun pdf(file: File, tab: CompanionTab, slots: Int): List<CaptureDraft> {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { document ->
                if (document.pageCount !in 1..slots) throw CaptureRefused(CaptureRefusal.LIMIT)
                return (0 until document.pageCount).map { index ->
                    document.openPage(index).use { page ->
                        val scale = CompanionPixels.MAX_EDGE.toFloat() / maxOf(page.width, page.height)
                        val bitmap = Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                            (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            CaptureDraft(tab, CaptureKind.FILE, safeTitle = "PDF · ${index + 1}/${document.pageCount}",
                                jpeg = encode(bitmap))
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }
    }

    private fun image(file: File): CompanionJpeg {
        val bitmap: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val scale = minOf(1f, CompanionPixels.MAX_EDGE.toFloat() / maxOf(width, height))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
            }
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2600) options.inSampleSize *= 2
            BitmapFactory.decodeFile(file.path, options) ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
        }
        return try { encode(bitmap) } finally { bitmap.recycle() }
    }

    private fun encode(bitmap: Bitmap): CompanionJpeg = CompanionPixels.file(bitmap)
        ?: throw CaptureRefused(CaptureRefusal.LIMIT)
}
