// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.CompanionPixels
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.ceil
import kotlin.math.sqrt

internal object CompanionFiles {
    fun prepare(context: Context, tab: CompanionTab, uri: Uri, slots: Int, access: CompanionAccess): List<CaptureDraft> {
        access.captureRefusal(tab)?.let { throw CaptureRefused(it) }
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
                else listOf(photo(file, tab))
        } finally {
            file.delete()
        }
    }

    /** Shared photos use the picker's pixel decode, metadata stripping and output size rules. */
    fun preparePhoto(context: Context, tab: CompanionTab, jpeg: ByteArray, access: CompanionAccess): CaptureDraft {
        access.captureRefusal(tab)?.let { throw CaptureRefused(it) }
        if (!handoffJpegInput(jpeg)) throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
        val file = File.createTempFile("companion-", ".jpeg", context.cacheDir)
        try {
            file.writeBytes(jpeg)
            return photo(file, tab, jpegOnly = true)
        } finally {
            file.delete()
        }
    }

    private fun photo(file: File, tab: CompanionTab, jpegOnly: Boolean = false): CaptureDraft =
        CaptureDraft(tab, CaptureKind.FILE, safeTitle = "Photo", jpeg = image(file, jpegOnly))

    /** A local video contributes decoded stills or contact sheets only. Never open or cache its file. */
    fun videoPicture(bytes: ByteArray): CompanionJpeg? {
        if (!handoffJpegInput(bytes)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType != "image/jpeg" || bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth.toLong() * bounds.outHeight > 4_194_304L) return null
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                require(info.mimeType == "image/jpeg" && info.size.width == bounds.outWidth &&
                    info.size.height == bounds.outHeight)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
        } else BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return try { encode(bitmap) } finally { bitmap.recycle() }
    }

    // OS-L46 accepts up to 12 JPEG attachments per turn. Fit every PDF page into that slot budget.
    private fun pdf(file: File, tab: CompanionTab, slots: Int): List<CaptureDraft> {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { document ->
                val total = document.pageCount
                if (total < 1) throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
                val perImage = ((total.toLong() + slots - 1) / slots).toInt()
                return (0 until total step perImage).map { start ->
                    val end = (start.toLong() + perImage).coerceAtMost(total.toLong()).toInt()
                    renderPdfPages(document, tab, start, end)
                }
            }
        }
    }

    private fun renderPdfPages(document: PdfRenderer, tab: CompanionTab, start: Int, end: Int): CaptureDraft {
        val count = end - start
        val columns = ceil(sqrt(count.toDouble())).toInt()
        val rows = ceil(count.toDouble() / columns).toInt()
        val side = CompanionPixels.MAX_EDGE
        if (columns > side || rows > side) throw CaptureRefused(CaptureRefusal.LIMIT)
        val dimensions = if (count > 1) side to side else document.openPage(start).use { page ->
            val scale = side.toFloat() / maxOf(page.width, page.height)
            (page.width * scale).roundToInt().coerceAtLeast(1) to (page.height * scale).roundToInt().coerceAtLeast(1)
        }
        val bitmap = Bitmap.createBitmap(dimensions.first, dimensions.second, Bitmap.Config.ARGB_8888)
        val text = StringBuilder()
        try {
            bitmap.eraseColor(Color.WHITE)
            for (index in start until end) {
                document.openPage(index).use { page ->
                    val tile = index - start
                    val column = tile % columns
                    val row = tile / columns
                    val clip = Rect(column * bitmap.width / columns, row * bitmap.height / rows,
                        (column + 1) * bitmap.width / columns, (row + 1) * bitmap.height / rows)
                    val scale = minOf(clip.width().toFloat() / page.width, clip.height().toFloat() / page.height)
                    val matrix = Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(clip.left + (clip.width() - page.width * scale) / 2,
                            clip.top + (clip.height() - page.height * scale) / 2)
                    }
                    page.render(bitmap, clip, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    if (Build.VERSION.SDK_INT >= 35 && text.length < SELECTION_LIMIT) {
                        for (block in page.textContents) {
                            val available = SELECTION_LIMIT - text.length
                            if (available < 2) break
                            text.append(block.text.limitCharacters(available - 1)).append('\n')
                        }
                    }
                }
            }
            val range = if (count == 1) "${start + 1}" else "${start + 1}–$end"
            return CaptureDraft(tab, CaptureKind.FILE, safeTitle = "PDF · $range/${document.pageCount}",
                text = text.toString().trim().takeIf(String::isNotEmpty), jpeg = encode(bitmap))
        } finally {
            bitmap.recycle()
        }
    }
    private fun image(file: File, jpegOnly: Boolean = false): CompanionJpeg {
        val bitmap: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                if (jpegOnly && info.mimeType != "image/jpeg") throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
                val width = info.size.width
                val height = info.size.height
                val scale = minOf(1f, CompanionPixels.MAX_EDGE.toFloat() / maxOf(width, height))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
                decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
            }
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0 || (jpegOnly && options.outMimeType != "image/jpeg")) {
                throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
            }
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
