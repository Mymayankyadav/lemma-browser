// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.provenance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import org.lemma.browser.lookups.ImageExif
import org.lemma.browser.lookups.ImageExifReader
import org.lemma.browser.lookups.LocalProvenanceImage
import org.lemma.browser.lookups.ProvenanceRun

/** Owner-selected files are read on demand. Both chat and Lens receive newly encoded pixels. */
object ProvenanceImages {
    private val io = Executors.newSingleThreadExecutor()

    fun localFile(context: Context, uri: Uri): LocalProvenanceImage {
        val resolver = context.applicationContext.contentResolver
        return LocalProvenanceImage {
            CompletableFuture.supplyAsync({
                runCatching {
                    if (uri.scheme != "content") return@supplyAsync null
                    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, size) }
                    if (size.outWidth <= 0 || size.outHeight <= 0) return@supplyAsync null
                    val options = BitmapFactory.Options()
                    while (maxOf(size.outWidth, size.outHeight) / options.inSampleSize.coerceAtLeast(1) >
                        ProvenanceRun.MAX_IMAGE_EDGE * 2) {
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    }
                    val pixels = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        ?: return@supplyAsync null
                    try { forChat(pixels) } finally { pixels.recycle() }
                }.getOrNull()
            }, io)
        }
    }

    fun exif(context: Context, uri: Uri): CompletableFuture<ImageExif?> {
        val resolver = context.applicationContext.contentResolver
        return CompletableFuture.supplyAsync({
            if (uri.scheme == "content") runCatching { resolver.openInputStream(uri)?.let(ImageExifReader::read) }.getOrNull()
            else null
        }, io)
    }

    fun forChat(pixels: Bitmap): ByteArray? {
        val edge = ProvenanceRun.MAX_IMAGE_EDGE
        val scale = minOf(1f, edge.toFloat() / maxOf(pixels.width, pixels.height))
        val scaled = if (scale == 1f) pixels else Bitmap.createScaledBitmap(
            pixels, (pixels.width * scale).toInt().coerceAtLeast(1), (pixels.height * scale).toInt().coerceAtLeast(1), true)
        try {
            val buffer = ByteArrayOutputStream()
            for (quality in listOf(88, 75, 60, 45)) {
                buffer.reset()
                if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, buffer) &&
                    buffer.size() <= ProvenanceRun.MAX_JPEG_BYTES) return buffer.toByteArray()
            }
            return null
        } finally {
            if (scaled !== pixels) scaled.recycle()
        }
    }
}
