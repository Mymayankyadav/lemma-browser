// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.media

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FilterReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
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
    fun stage(source: InputStream, media: Boolean): File {
        val staged = File.createTempFile("drive-download-", ".part", cache).also { file = it }
        source.use { input ->
            staged.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    check(progress())
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (media) check(total <= MAX_STAGED_MEDIA_BYTES)
                    output.write(buffer, 0, count)
                }
            }
        }
        check(progress())
        return staged
    }

    val screened = runCatching {
        if (verified) {
            val staged = stage(body, media = true)
            check(verifyDirectMediaFile(staged, address, mime))
            staged.replay()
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
                    type == "application/octet-stream" && address.path.orEmpty().endsWith(".gz", ignoreCase = true)
                text.startsWith("\u00d0\u00cf\u0011\u00e0\u00a1\u00b1\u001a\u00e1") -> type in setOf(
                    "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint",
                    "application/vnd.ms-office", "application/octet-stream",
                )
                else -> false
            }
            // Opaque binary requires positive non-media identification. Container headers can follow a free/skip box.
            input.reset()
            if (recognizedFile) input else {
                check(type?.startsWith("text/") == true ||
                    type in setOf(null, "application/octet-stream", "application/json", "application/xml",
                        "application/typescript", "application/x-typescript"))
                check(used > 0 && !hasTransportPackets(prefix, used))
                val staged = stage(input, media = false)
                check(!hasMediaHeader(staged, text))
                checkOrdinaryText(staged, mime, text, progress)
                staged.replay()
            }
        }
    }.getOrNull()
    if (screened == null) {
        file?.delete()
        runCatching { body.close() }
    }
    return screened
}

private fun File.replay(): InputStream = object : FileInputStream(this) {
    override fun close() { try { super.close() } finally { this@replay.delete() } }
}

private fun hasTransportPackets(prefix: ByteArray, size: Int): Boolean =
    listOf(0 to 188, 4 to 192, 0 to 204).any { (start, packet) ->
        size > start + packet * 2 && (0..2).all { prefix[start + it * packet] == 0x47.toByte() }
    }

private fun hasMediaHeader(file: File, prefix: String): Boolean {
    if (prefix.startsWith("\u001a\u0045\u00df\u00a3") || prefix.startsWith("OggS") || prefix.startsWith("fLaC") ||
        prefix.startsWith("RIFF") && prefix.drop(8).startsWith("WAVE")) return true
    return RandomAccessFile(file, "r").use { input ->
        runCatching { input.hasMp3Frame() }.getOrDefault(false) || runCatching {
            input.seek(0)
            input.mp4Boxes(input.length()).any { it.type == "ftyp" || it.type == "moov" }
        }.getOrDefault(false)
    }
}

private val contentCharset = Regex(""";\s*charset\s*=\s*(?:"([^"]+)"|([^;\s]+))""", RegexOption.IGNORE_CASE)
private val xmlCharset = Regex("""^<\?xml\s+[^?]*encoding\s*=\s*['"]([A-Za-z0-9._-]+)['"]""")

private fun attachmentCharset(prefix: String): Charset = when {
    prefix.startsWith("\u0000\u0000\u00fe\u00ff") || prefix.startsWith("\u00ff\u00fe\u0000\u0000") -> Charset.forName("UTF-32")
    prefix.startsWith("\u00fe\u00ff") || prefix.startsWith("\u00ff\u00fe") -> Charsets.UTF_16
    else -> xmlCharset.find(prefix)?.groupValues?.get(1)?.let(Charset::forName) ?: Charsets.UTF_8
}

/** XML permits a long prologue before MPD. Check the full text with bounded memory. */
private fun checkOrdinaryText(file: File, mime: String?, prefix: String, progress: () -> Boolean) {
    val intrinsic = attachmentCharset(prefix)
    val declared = contentCharset.find(mime.orEmpty())?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        ?.let(Charset::forName) ?: intrinsic
    // A response label can lie about an otherwise recognizable playlist's encoding.
    if (declared != intrinsic) {
        val decoder = intrinsic.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        attachmentReader(file, decoder, progress, strictText = false).use { check(!it.isStreamingManifest()) }
    }
    attachmentReader(file, declared.newDecoder(), progress, strictText = true).use { reader ->
        check(!reader.isStreamingManifest())
        val buffer = CharArray(16 * 1024)
        while (reader.read(buffer) >= 0) { /* Validate the declared encoding through EOF. */ }
    }
    check(progress())
}

private fun attachmentReader(file: File, decoder: CharsetDecoder, progress: () -> Boolean, strictText: Boolean): BufferedReader =
    object : FilterReader(InputStreamReader(file.inputStream(), decoder)) {
        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            check(progress())
            val count = super.read(buffer, offset, length)
            if (strictText) check((offset until offset + count).none { buffer[it].code in 0..31 && buffer[it] !in "\t\n\r" })
            return count
        }
    }.buffered()

private fun BufferedReader.isStreamingManifest(): Boolean {
    consume("\uFEFF")
    skipWhitespace()
    if (consume("#EXTM3U", ignoreCase = true)) {
        val next = read()
        return next < 0 || next.toChar().isWhitespace()
    }
    while (true) {
        when {
            consume("<!--") -> skipThrough("-->")
            consume("<?") -> skipThrough("?>")
            consume("<!DOCTYPE", ignoreCase = true) -> skipDoctype()
            else -> return hasDashRoot()
        }
        skipWhitespace()
    }
}

private fun BufferedReader.hasDashRoot(): Boolean {
    if (!consume("<")) return false
    val dash = "MPD"
    var matched = true
    var length = 0
    var qualified = false
    while (true) {
        val token = read()
        if (token < 0) return false
        val character = token.toChar()
        when {
            character == ':' && !qualified && length > 0 -> {
                qualified = true
                length = 0
                matched = true
            }
            character.isLetterOrDigit() || character in ".-_" -> {
                matched = matched && length < dash.length && dash[length].equals(character, ignoreCase = true)
                length = (length + 1).coerceAtMost(dash.length + 1)
            }
            else -> return matched && length == dash.length && (character.isWhitespace() || character in ">/")
        }
    }
}

private fun BufferedReader.skipDoctype() {
    var quote: Char? = null
    var subset = 0
    while (true) {
        val next = read()
        if (next < 0) return
        val token = next.toChar()
        when {
            quote != null -> if (token == quote) quote = null
            token == '<' && consume("!--") -> skipThrough("-->")
            token == '\'' || token == '"' -> quote = token
            token == '[' -> subset++
            token == ']' -> subset--
            token == '>' && subset == 0 -> return
        }
    }
}

private fun BufferedReader.consume(token: String, ignoreCase: Boolean = false): Boolean {
    mark(token.length)
    for (expected in token) {
        val next = read()
        if (next < 0 || !expected.equals(next.toChar(), ignoreCase)) {
            reset()
            return false
        }
    }
    return true
}

private fun BufferedReader.skipThrough(token: String) {
    val suffix = token.substring(1)
    while (true) {
        val next = read()
        if (next < 0 || next == token[0].code && consume(suffix)) return
    }
}

private fun BufferedReader.skipWhitespace() {
    while (true) {
        mark(1)
        val next = read()
        if (next < 0 || !next.toChar().isWhitespace()) {
            reset()
            return
        }
    }
}
