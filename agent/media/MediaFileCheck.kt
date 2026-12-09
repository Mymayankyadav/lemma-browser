// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.media

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URI
import java.util.Locale

const val MAX_STAGED_MEDIA_BYTES = 1024L * 1024 * 1024

/** A fresh HTTP response can differ from the source the decoder inspected. Fail closed before publication. */
fun verifyDirectMediaFile(file: File, address: URI, mime: String?): Boolean {
    return verifiedMediaSuffix(file, address, mime) != null
}

/** A site download may use an opaque URL. Its response must still be a complete clear file. */
fun verifiedMediaSuffix(file: File, address: URI, mime: String?, siteOffered: Boolean = false): String? {
    val type = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    if (file.length() !in 1..MAX_STAGED_MEDIA_BYTES) return null
    val extension = if (MediaSource.isDirectPath(address)) address.path.substringAfterLast('.').lowercase(Locale.ROOT)
    else if (siteOffered) when (type) {
        "video/mp4" -> "mp4"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "audio/webm", "video/webm" -> "webm"
        "audio/mpeg", "audio/mp3" -> "mp3"
        else -> return null
    } else return null
    val verified = runCatching {
        RandomAccessFile(file, "r").use { input ->
            when (extension) {
                "mp4", "m4a" -> type in setOf("video/mp4", "audio/mp4", "audio/x-m4a", "application/octet-stream") &&
                    input.isClearMp4()
                "webm" -> type in setOf("video/webm", "audio/webm", "application/octet-stream") && input.isClearWebm()
                "mp3" -> type in setOf("audio/mpeg", "audio/mp3", "application/octet-stream") && input.hasMp3Frame()
                else -> false
            }
        }
    }.getOrDefault(false)
    return extension.takeIf { verified }
}

private data class Mp4Box(val type: String, val data: Long, val end: Long)

private fun RandomAccessFile.mp4Boxes(end: Long): Sequence<Mp4Box> = sequence {
    while (filePointer < end) {
        val start = filePointer
        require(end - start >= 8)
        val length = readInt().toLong() and 0xffffffffL
        val type = ByteArray(4).also(::readFully).toString(Charsets.US_ASCII)
        val actual = when (length) {
            0L -> end - start
            1L -> readLong()
            else -> length
        }
        require(actual >= filePointer - start && actual <= end - start)
        val box = Mp4Box(type, filePointer, start + actual)
        yield(box)
        seek(box.end)
    }
}

private val encryptedMp4 = setOf("pssh", "sinf", "schm", "senc", "tenc", "encv", "enca", "encs", "enct", "drmi", "drms")
private val mp4Containers = setOf("moov", "trak", "mdia", "minf", "stbl", "moof", "traf")
private val playableMp4 = setOf("avc1", "avc3", "hvc1", "hev1", "av01", "vp08", "vp09", "mp4v", "mp4a", "Opus", "fLaC", "alac")

private fun RandomAccessFile.isClearMp4(): Boolean {
    var format = false
    var hasMovie = false
    var hasData = false
    var samples = 0
    fun walk(end: Long, depth: Int) {
        require(depth <= 8)
        for (box in mp4Boxes(end)) {
            require(box.type !in encryptedMp4)
            when {
                depth == 0 && box.type == "ftyp" -> format = true
                depth == 0 && box.type == "mdat" && box.end > box.data -> hasData = true
                box.type in mp4Containers -> {
                    if (depth == 0 && box.type == "moov") hasMovie = true
                    walk(box.end, depth + 1)
                }
                box.type == "stsd" -> {
                    require(box.end - box.data >= 8)
                    readInt() // FullBox version and flags
                    val count = readInt()
                    require(count in 1..64)
                    var entries = 0
                    for (sample in mp4Boxes(box.end)) {
                        require(sample.type !in encryptedMp4)
                        if (sample.type in playableMp4) samples++
                        entries++
                    }
                    require(entries == count)
                }
            }
        }
    }
    walk(length(), 0)
    return format && hasMovie && hasData && samples > 0
}

private data class EbmlElement(val id: Long, val end: Long)

private fun RandomAccessFile.ebmlNumber(identifier: Boolean): Pair<Long, Boolean> {
    val first = readUnsignedByte()
    require(first != 0)
    val width = Integer.numberOfLeadingZeros(first) - 23
    require(width in 1..(if (identifier) 4 else 8))
    var number = if (identifier) first.toLong() else (first and (0xff ushr width)).toLong()
    repeat(width - 1) { number = (number shl 8) or readUnsignedByte().toLong() }
    return number to (!identifier && number == ((1L shl (width * 7)) - 1))
}

private fun RandomAccessFile.ebmlElements(end: Long): Sequence<EbmlElement> = sequence {
    while (filePointer < end) {
        val (id) = ebmlNumber(identifier = true)
        val (size, unknown) = ebmlNumber(identifier = false)
        require(!unknown || id == 0x18538067L)
        require(unknown || size <= end - filePointer)
        val element = EbmlElement(id, if (unknown) end else filePointer + size)
        yield(element)
        seek(element.end)
    }
}

private fun RandomAccessFile.isClearWebm(): Boolean {
    var webm = false
    var tracks = 0
    var cluster = false
    for (root in ebmlElements(length())) when (root.id) {
        0x1a45dfa3L -> for (header in ebmlElements(root.end)) {
            if (header.id == 0x4282L && header.end - filePointer == 4L) {
                webm = ByteArray(4).also(::readFully).toString(Charsets.US_ASCII) == "webm"
            }
        }
        0x18538067L -> for (section in ebmlElements(root.end)) {
            if (section.id == 0x1f43b675L) cluster = true
            if (section.id == 0x1654ae6bL) for (track in ebmlElements(section.end)) {
                if (track.id != 0xaeL) continue
                tracks++
                for (setting in ebmlElements(track.end)) require(setting.id != 0x6d80L) // ContentEncodings
            }
        }
    }
    return webm && tracks > 0 && cluster
}

private fun RandomAccessFile.hasMp3Frame(): Boolean {
    if (length() < 4) return false
    if (length() >= 10 && readUnsignedByte() == 'I'.code && readUnsignedByte() == 'D'.code &&
        readUnsignedByte() == '3'.code
    ) {
        seek(6)
        var tagSize = 0
        repeat(4) {
            val size = readUnsignedByte()
            require(size < 128)
            tagSize = (tagSize shl 7) or size
        }
        seek(10L + tagSize)
    } else seek(0)
    val header = readInt()
    return header ushr 21 == 0x7ff && (header ushr 17 and 3) == 1 &&
        (header ushr 19 and 3) != 1 && (header ushr 12 and 15) in 1..14 && (header ushr 10 and 3) != 3
}

/** Preserve the ordinary Drive download path while excluding media concealed by an opaque response type. */
fun screenMediaDownload(
    body: InputStream, address: URI, mime: String?, verified: Boolean, cache: File,
    progress: () -> Boolean = { true },
): InputStream? {
    var file: File? = null
    val screened = runCatching {
        if (verified) {
            val staged = File.createTempFile("drive-media-", ".part", cache).also { file = it }
            body.use { input ->
                staged.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        check(progress())
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_STAGED_MEDIA_BYTES)
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(progress())
            check(verifyDirectMediaFile(staged, address, mime))
            object : FileInputStream(staged) {
                override fun close() { try { super.close() } finally { staged.delete() } }
            }
        } else {
            check(!MediaSource.mayBeDownload(address, mime))
            val input = BufferedInputStream(body)
            val prefix = ByteArray(512)
            input.mark(prefix.size)
            var used = 0
            while (used < prefix.size) {
                val count = input.read(prefix, used, prefix.size - used)
                if (count <= 0) break
                used += count
            }
            val text = String(prefix, 0, used, Charsets.ISO_8859_1)
            val type = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            val recognizedFile = when {
                text.startsWith("%PDF-") -> type in setOf("application/pdf", "application/octet-stream")
                text.startsWith("\u0089PNG\r\n\u001a\n") -> type in setOf("image/png", "application/octet-stream")
                text.startsWith("\u00ff\u00d8\u00ff") -> type in setOf("image/jpeg", "application/octet-stream")
                text.startsWith("GIF87a") || text.startsWith("GIF89a") -> type in setOf("image/gif", "application/octet-stream")
                text.startsWith("RIFF") && text.drop(8).startsWith("WEBP") -> type in setOf("image/webp", "application/octet-stream")
                text.length >= 12 && text.substring(4, 8) == "ftyp" -> type in setOf("image/avif", "image/heic") &&
                    text.substring(8, 12) in setOf("avif", "avis", "heic", "heix")
                text.startsWith("PK\u0003\u0004") || text.startsWith("PK\u0005\u0006") ->
                    type in setOf("application/zip", "application/x-zip-compressed", "application/octet-stream") ||
                        type?.startsWith("application/vnd.openxmlformats-officedocument.") == true ||
                        type?.startsWith("application/vnd.oasis.opendocument.") == true
                text.startsWith("\u001f\u008b\u0008") -> type in setOf("application/gzip", "application/x-gzip") ||
                    type == "application/octet-stream" && address.path.endsWith(".gz", ignoreCase = true)
                else -> false
            }
            // Opaque binary requires positive non-media identification. Container headers can follow a free/skip box.
            input.reset()
            if (recognizedFile) input else {
                check(type?.startsWith("text/") == true ||
                    type in setOf(null, "application/octet-stream", "application/json", "application/xml",
                        "application/typescript", "application/x-typescript"))
                ordinaryTextDownload(input, progress)
            }
        }
    }.getOrNull()
    if (screened == null) {
        file?.delete()
        runCatching { body.close() }
    }
    return screened
}

/** XML permits an arbitrarily long prologue before MPD. Screen the complete bounded text before replaying it. */
private fun ordinaryTextDownload(input: InputStream, progress: () -> Boolean): ByteArrayInputStream {
    val bytes = input.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            check(progress())
            val n = it.read(buffer)
            if (n < 0) break
            check(output.size() + n <= 16 * 1024 * 1024)
            output.write(buffer, 0, n)
        }
        output.toByteArray()
    }
    check(bytes.isNotEmpty() && bytes.none { it.toInt() in 0..31 && it != 9.toByte() && it != 10.toByte() && it != 13.toByte() })
    val transport = listOf(0 to 188, 4 to 192, 0 to 204).any { (start, packet) ->
        bytes.size > start + packet * 2 && (0..2).all { bytes[start + it * packet] == 0x47.toByte() }
    }
    check(!transport)
    val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    check(!text.isStreamingManifest())
    return ByteArrayInputStream(bytes)
}

private val dashRoot = Regex("<(?:[\\w.-]+:)?MPD(?:[\\s>/])", RegexOption.IGNORE_CASE)

private fun String.isStreamingManifest(): Boolean {
    var offset = if (startsWith('\uFEFF')) 1 else 0
    fun skipWhitespace() { while (offset < length && this[offset].isWhitespace()) offset++ }
    fun skipThrough(end: String, start: Int) {
        val marker = indexOf(end, start)
        offset = if (marker < 0) length else marker + end.length
    }
    skipWhitespace()
    if (regionMatches(offset, "#EXTM3U", 0, 7, ignoreCase = true) &&
        getOrNull(offset + 7)?.let { !it.isWhitespace() } != true) return true
    while (offset < length) {
        when {
            startsWith("<!--", offset) -> skipThrough("-->", offset + 4)
            startsWith("<?", offset) -> skipThrough("?>", offset + 2)
            startsWith("<!DOCTYPE", offset, ignoreCase = true) -> offset = endOfDoctype(offset + 9)
            else -> return dashRoot.matchAt(this, offset) != null
        }
        skipWhitespace()
    }
    return false
}

private fun String.endOfDoctype(start: Int): Int {
    var quote: Char? = null
    var subset = 0
    var offset = start
    while (offset < length) {
        val token = this[offset]
        if (quote == null && startsWith("<!--", offset)) {
            val end = indexOf("-->", offset + 4)
            if (end < 0) return length
            offset = end + 3
            continue
        }
        when {
            quote != null -> if (token == quote) quote = null
            token == '\'' || token == '"' -> quote = token
            token == '[' -> subset++
            token == ']' -> subset--
            token == '>' && subset == 0 -> return offset + 1
        }
        offset++
    }
    return length
}
