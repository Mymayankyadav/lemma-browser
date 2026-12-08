// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

internal enum class MiniFaviconEncoding { BITMAP, ICO }

internal fun faviconEncoding(bytes: ByteArray): MiniFaviconEncoding? = when {
    bytes.hasSignature(0, 0, 0, 1, 0) -> MiniFaviconEncoding.ICO
    hasPngSignature(bytes) || bytes.hasSignature(0, 0xff, 0xd8, 0xff) ||
        bytes.hasSignature(0, 0x47, 0x49, 0x46, 0x38) || bytes.hasSignature(0, 0x42, 0x4d) ||
        (bytes.hasSignature(0, 0x52, 0x49, 0x46, 0x46) && bytes.hasSignature(8, 0x57, 0x45, 0x42, 0x50)) ->
        MiniFaviconEncoding.BITMAP
    else -> null
}

internal fun hasPngSignature(bytes: ByteArray, offset: Int = 0): Boolean =
    bytes.hasSignature(offset, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

internal data class MiniIcoFrame(val width: Int, val height: Int, val offset: Int, val length: Int)

internal fun faviconIcoFrames(bytes: ByteArray): List<MiniIcoFrame> {
    if (bytes.size < 6 || faviconEncoding(bytes) != MiniFaviconEncoding.ICO) return emptyList()
    val count = bytes.little16(4)
    val directoryEnd = 6 + count * 16
    if (count !in 1..64 || directoryEnd > bytes.size) return emptyList()
    return (0 until count).mapNotNull { index ->
        val entry = 6 + index * 16
        val size = bytes.little32(entry + 8)
        val offset = bytes.little32(entry + 12)
        if (offset < directoryEnd || size == 0L || offset + size > bytes.size) return@mapNotNull null
        val width = bytes.unsigned(entry).takeUnless { it == 0 } ?: 256
        val height = bytes.unsigned(entry + 1).takeUnless { it == 0 } ?: 256
        MiniIcoFrame(width, height, offset.toInt(), size.toInt())
    }
}

/** Decodes the uncompressed 24/32-bit DIB frames used by traditional Windows ICO files. */
internal fun faviconIcoPixels(bytes: ByteArray, frame: MiniIcoFrame): IntArray? {
    val start = frame.offset
    if (start !in bytes.indices || frame.length !in 40..(bytes.size - start) ||
        frame.width !in 1..256 || frame.height !in 1..256) return null
    val end = start + frame.length
    val header = bytes.little32(start)
    if (header !in 40L..124L || start + header > end || bytes.little32(start + 4) != frame.width.toLong() ||
        bytes.little32(start + 8) != frame.height * 2L || bytes.little16(start + 12) != 1 ||
        bytes.little32(start + 16) != 0L || bytes.little32(start + 32) != 0L) return null
    val bits = bytes.little16(start + 14)
    if (bits != 24 && bits != 32) return null

    val pixelsStart = start + header.toInt()
    val stride = ((frame.width * bits + 31) / 32) * 4
    val maskStart = pixelsStart + stride * frame.height
    if (maskStart > end) return null
    val maskStride = ((frame.width + 31) / 32) * 4
    val hasMask = maskStart + maskStride * frame.height <= end
    val pixels = IntArray(frame.width * frame.height)
    var hasAlpha = false
    for (y in 0 until frame.height) {
        val row = pixelsStart + (frame.height - 1 - y) * stride
        for (x in 0 until frame.width) {
            val pixel = row + x * (bits / 8)
            val alpha = if (bits == 32) bytes.unsigned(pixel + 3) else 0
            hasAlpha = hasAlpha || alpha != 0
            pixels[y * frame.width + x] = (alpha shl 24) or (bytes.unsigned(pixel + 2) shl 16) or
                (bytes.unsigned(pixel + 1) shl 8) or bytes.unsigned(pixel)
        }
    }
    if (!hasAlpha) {
        for (y in 0 until frame.height) {
            for (x in 0 until frame.width) {
                val mask = maskStart + (frame.height - 1 - y) * maskStride + x / 8
                val transparent = hasMask && bytes.unsigned(mask) and (0x80 shr (x % 8)) != 0
                val index = y * frame.width + x
                if (!transparent) pixels[index] = pixels[index] or (0xff shl 24)
            }
        }
    }
    return pixels
}

private fun ByteArray.hasSignature(offset: Int, vararg signature: Int): Boolean =
    offset in 0..(size - signature.size) && signature.indices.all { unsigned(offset + it) == signature[it] }

private fun ByteArray.unsigned(offset: Int): Int = this[offset].toInt() and 0xff
private fun ByteArray.little16(offset: Int): Int = unsigned(offset) or (unsigned(offset + 1) shl 8)
private fun ByteArray.little32(offset: Int): Long =
    little16(offset).toLong() or (little16(offset + 2).toLong() shl 16)
