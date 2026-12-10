// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

data class ImageExif(val date: LocalDateTime?, val camera: String?, val software: String?)

/** Reads the pinned set of TIFF tags from JPEG APP1. The GPS directory is never traversed. */
object ImageExifReader {
    fun read(input: InputStream): ImageExif? = runCatching {
        input.buffered().use { stream ->
            val jpeg = DataInputStream(stream)
            if (jpeg.readUnsignedShort() != 0xffd8) return null
            var remaining = 512 * 1024
            while (remaining > 0) {
                if (jpeg.readUnsignedByte() != 0xff) return null
                var marker = jpeg.readUnsignedByte()
                remaining -= 2
                while (marker == 0xff && remaining-- > 0) marker = jpeg.readUnsignedByte()
                if (remaining <= 0 || marker in listOf(0xda, 0xd9)) return null
                val size = jpeg.readUnsignedShort() - 2
                if (size < 0 || size > remaining - 2) return null
                remaining -= size + 2
                if (marker == 0xe1) {
                    val payload = ByteArray(size).also(jpeg::readFully)
                    if (payload.size >= 14 && EXIF.indices.all { payload[it] == EXIF[it] }) {
                        return Tiff(ByteBuffer.wrap(payload, 6, payload.size - 6).slice()).read()
                    }
                } else {
                    var left = size
                    while (left > 0) {
                        val skipped = jpeg.skipBytes(left)
                        if (skipped == 0) return null
                        left -= skipped
                    }
                }
            }
            null
        }
    }.getOrNull()

    private val EXIF = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0)
    private val DATE = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)

    private class Tiff(private val data: ByteBuffer) {
        fun read(): ImageExif? {
            data.order(when (data.getShort(0).toInt()) {
                0x4949 -> ByteOrder.LITTLE_ENDIAN
                0x4d4d -> ByteOrder.BIG_ENDIAN
                else -> return null
            })
            if (word(2) != 42) return null
            val root = directory(data.getInt(4), setOf(0x010f, 0x0110, 0x0131, 0x0132, 0x8769))
            val original = root[0x8769]?.takeIf { word(it + 2) == 4 && data.getInt(it + 4) == 1 }
                ?.let { directory(data.getInt(it + 8), setOf(0x9003, 0x9004)) }.orEmpty()
            val date = listOf(original[0x9003], original[0x9004], root[0x0132]).firstNotNullOfOrNull { entry ->
                text(entry)?.let { runCatching { LocalDateTime.parse(it, DATE) }.getOrNull() }
            }
            val camera = listOfNotNull(text(root[0x010f]), text(root[0x0110])).distinct().joinToString(" ")
            val software = text(root[0x0131])
            return ImageExif(date, camera.ifBlank { null }, software).takeIf {
                it.date != null || it.camera != null || it.software != null
            }
        }

        private fun word(offset: Int) = data.getShort(offset).toInt() and 0xffff

        private fun directory(offset: Int, tags: Set<Int>): Map<Int, Int> {
            if (offset !in 8..data.limit() - 2) return emptyMap()
            val count = word(offset)
            if (count > 256 || count * 12 > data.limit() - offset - 2) return emptyMap()
            return buildMap {
                repeat(count) { index ->
                    val entry = offset + 2 + index * 12
                    val tag = word(entry)
                    if (tag in tags) putIfAbsent(tag, entry)
                }
            }
        }

        private fun text(entry: Int?): String? {
            if (entry == null || word(entry + 2) != 2) return null
            val size = data.getInt(entry + 4)
            if (size !in 2..128) return null
            val start = if (size <= 4) entry + 8 else data.getInt(entry + 8)
            if (start !in 8..data.limit() - size || data.get(start + size - 1).toInt() != 0) return null
            val bytes = ByteArray(size - 1) { data.get(start + it) }
            if (bytes.any { it !in 0x20..0x7e }) return null
            return bytes.toString(Charsets.US_ASCII).trim().ifBlank { null }
        }
    }
}
