// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.lemma.browser.shell.webAddress
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Locale
import java.net.URI

enum class DownloadState { DOWNLOADING, PAUSED, COMPLETE, FAILED, CANCELLED, WAITING_WIFI }
enum class DownloadCategory { ALL, DOCUMENTS, IMAGES, VIDEO, AUDIO, OTHER }
enum class DownloadRisk { APK, SCRIPT }
enum class DownloadFileAction { OPEN, OPEN_WITH, SHARE, SHOW_IN_FOLDER, DELETE }

data class DownloadRecord internal constructor(
    val id: String,
    val name: String,
    val mimeType: String,
    val sourceHost: String,
    val createdAtMillis: Long,
    val bytesDownloaded: Long,
    val totalBytes: Long?,
    val state: DownloadState,
    internal val sourceAddress: String?,
    internal val retryAddress: String?,
    internal val location: String?,
    internal val generatedPdf: Boolean = false,
    internal val readyToPublish: Boolean = false,
    internal val declaredRisk: DownloadRisk? = null,
    internal val fileIdentity: String? = null,
    internal val sourceTitle: String? = null,
    internal val offlineLinkPending: Boolean = false,
    internal val canPause: Boolean = false,
    internal val restarted: Boolean = false,
) {
    val risk: DownloadRisk? get() = downloadRisk(name, mimeType) ?: declaredRisk
    val isPdf: Boolean get() = normalMimeType(mimeType) in PDF_TYPES || fileExtension(name) == "pdf"
    val canRetry: Boolean get() = state == DownloadState.FAILED &&
        (offlineLinkPending || readyToPublish || retryAddress != null || (generatedPdf && sourceAddress != null))

    val category: DownloadCategory get() {
        val type = normalMimeType(mimeType)
        val extension = fileExtension(name)
        return when {
            risk != null -> DownloadCategory.OTHER
            type.startsWith("image/") || extension in IMAGE_EXTENSIONS -> DownloadCategory.IMAGES
            type.startsWith("video/") || extension in VIDEO_EXTENSIONS -> DownloadCategory.VIDEO
            type.startsWith("audio/") || extension in AUDIO_EXTENSIONS -> DownloadCategory.AUDIO
            isPdf || type.startsWith("text/") || type in DOCUMENT_TYPES ||
                extension in DOCUMENT_EXTENSIONS -> DownloadCategory.DOCUMENTS
            else -> DownloadCategory.OTHER
        }
    }

    fun matchesSource(url: String): Boolean = sourceAddress != null && sourceAddress == downloadPageAddress(url)
}

internal fun downloadAddress(value: String): String? =
    downloadPageAddress(value)?.substringBefore('#')

internal fun downloadPageAddress(value: String): String? =
    value.takeIf { it.length <= 8192 }?.let(::webAddress)?.toASCIIString()

internal fun retryDownloadAddress(value: String): String? = downloadAddress(value) ?: value.takeIf {
    it.startsWith("blob:") && it.length <= 8192 && downloadPageAddress(it.removePrefix("blob:")) != null
}

internal fun downloadOrigin(value: String): String? = downloadPageAddress(value.removePrefix("blob:"))?.let {
    val uri = URI(it)
    val scheme = uri.scheme.lowercase(Locale.ROOT)
    val port = if (uri.port >= 0) uri.port else if (scheme == "https") 443 else 80
    "$scheme://${uri.host.lowercase(Locale.ROOT)}:$port"
}

internal fun downloadRisk(name: String, mimeType: String): DownloadRisk? {
    val extension = fileExtension(name)
    val type = normalMimeType(mimeType)
    return when {
        extension == "apk" || type == "application/vnd.android.package-archive" -> DownloadRisk.APK
        extension in SCRIPT_EXTENSIONS || type in SCRIPT_TYPES -> DownloadRisk.SCRIPT
        else -> null
    }
}

internal fun normalMimeType(type: String?): String =
    type.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        .takeIf { it.length <= 127 && MIME_TYPE.matches(it) } ?: "application/octet-stream"

private fun fileExtension(name: String) = name.trimEnd().substringAfterLast('.', "").lowercase(Locale.ROOT)

private val MIME_TYPE = Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
private val PDF_TYPES = setOf("application/pdf", "application/x-pdf")
private val IMAGE_EXTENSIONS = setOf("avif", "bmp", "gif", "heic", "heif", "ico", "jpeg", "jpg", "png", "svg", "tif", "tiff", "webp")
private val VIDEO_EXTENSIONS = setOf("3gp", "avi", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "ogv", "webm", "wmv")
private val AUDIO_EXTENSIONS = setOf("aac", "flac", "m4a", "mid", "mp3", "oga", "ogg", "opus", "wav", "wma")
private val DOCUMENT_EXTENSIONS = setOf("csv", "doc", "docx", "epub", "htm", "html", "json", "md", "odf",
    "odg", "odp", "ods", "odt", "pdf", "ppt", "pptx", "rtf", "txt", "xls", "xlsx", "xml")
private val DOCUMENT_TYPES = setOf("application/epub+zip", "application/json", "application/msword",
    "application/rtf", "application/vnd.ms-excel", "application/vnd.ms-powerpoint", "application/xml") +
    setOf("spreadsheetml.sheet", "wordprocessingml.document", "presentationml.presentation")
        .map { "application/vnd.openxmlformats-officedocument.$it" } +
    setOf("graphics", "presentation", "spreadsheet", "text").map { "application/vnd.oasis.opendocument.$it" }
private val SCRIPT_EXTENSIONS = setOf("bat", "bash", "cgi", "cmd", "command", "csh", "fish", "hta",
    "js", "jse", "mjs", "php", "pl", "ps1", "psm1", "py", "pyw", "rb", "sh", "vbe", "vbs", "wsf", "zsh")
private val SCRIPT_TYPES = setOf("application/javascript", "application/x-bat", "application/x-csh",
    "application/x-httpd-php", "application/x-javascript", "application/x-msdos-program",
    "application/x-perl", "application/x-powershell", "application/x-python", "application/x-ruby",
    "application/x-sh", "application/x-shellscript", "application/x-vbscript", "text/javascript",
    "text/x-perl", "text/x-python", "text/x-ruby", "text/x-shellscript", "text/vbscript")

/** The removed rows keep their current transfer state until the caller's Undo expires. */
class DownloadRemoval internal constructor(internal val owner: DownloadStore, internal val entries: List<DownloadEntry>) {
    val count: Int get() = entries.size
    internal var restored = false
}

internal class DownloadEntry(var record: DownloadRecord)

/** One writer owns the index and updates the dedicated on-device snapshot atomically. */
internal class DownloadStore(private val file: File) {
    private val pending = File(file.parentFile, "${file.name}.new")
    private val visible = read().associateByTo(linkedMapOf()) { it.record.id }

    /** Active transfers can supply controls even after their persisted history has been cleared. */
    fun records(active: Collection<DownloadEntry> = emptyList()): List<DownloadRecord> =
        (visible.values.asSequence().map { it.record } + active.asSequence().map { it.record }.filter {
            it.state == DownloadState.DOWNLOADING || it.state == DownloadState.PAUSED || it.state == DownloadState.WAITING_WIFI
        }).distinctBy { it.id }
            .sortedWith(compareByDescending<DownloadRecord> { it.createdAtMillis }.thenByDescending { it.id })
            .toList()

    fun get(id: String): DownloadEntry? = visible[id]

    fun add(entry: DownloadEntry) {
        val id = entry.record.id
        check(id !in visible)
        save(visible.values.map { it.record } + entry.record)
        visible[id] = entry
    }

    /** A hidden transfer can finish without restoring its row. */
    fun update(entry: DownloadEntry, record: DownloadRecord): Boolean {
        check(entry.record.id == record.id)
        val listed = visible[record.id] === entry
        if (listed) save(visible.values.map { if (it === entry) record else it.record })
        entry.record = record
        return listed
    }

    fun remove(id: String): DownloadRemoval = removeWhere { it.id == id }

    fun removeInRange(since: Long, until: Long): DownloadRemoval =
        removeWhere { it.createdAtMillis in since..until }

    private fun removeWhere(match: (DownloadRecord) -> Boolean): DownloadRemoval {
        val removed = visible.values.filter { match(it.record) }
        if (removed.isNotEmpty()) {
            val ids = removed.mapTo(hashSetOf()) { it.record.id }
            save(visible.values.map { it.record }.filterNot { it.id in ids })
            ids.forEach(visible::remove)
        }
        return DownloadRemoval(this, removed)
    }

    fun restore(removal: DownloadRemoval) {
        require(removal.owner === this)
        if (removal.restored || removal.entries.isEmpty()) return
        val restored = removal.entries.filterNot { it.record.id in visible }
        if (restored.isNotEmpty()) {
            save((visible.values + restored).map { it.record })
            restored.forEach { visible[it.record.id] = it }
        }
        removal.restored = true
    }

    private fun read(): List<DownloadEntry> {
        Files.deleteIfExists(pending.toPath())
        if (!file.exists()) return emptyList()
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val version = input.readUTF()
            if (version !in setOf(VERSION, TITLE_VERSION, IDENTITY_VERSION, LEGACY_VERSION)) throw IOException("Unsupported downloads list")
            val count = input.readInt()
            if (count < 0 || count > file.length()) throw IOException("Invalid downloads list")
            val rows = List(count) { DownloadEntry(input.readRecord(version)) }
            if (input.read() != -1) throw IOException("Invalid downloads list length")
            rows
        }
    }

    private fun save(records: List<DownloadRecord>) {
        try {
            FileOutputStream(pending).use { stream ->
                val output = DataOutputStream(stream.buffered())
                output.writeUTF(VERSION)
                output.writeInt(records.size)
                records.forEach { output.writeRecord(it) }
                output.flush()
                stream.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun DataInputStream.readRecord(version: String) = DownloadRecord(
        id = readUTF(),
        name = readUTF(),
        mimeType = readUTF(),
        sourceHost = readUTF(),
        createdAtMillis = readLong(),
        bytesDownloaded = readLong(),
        totalBytes = readLong().takeIf { it >= 0 },
        state = DownloadState.valueOf(readUTF()),
        sourceAddress = readNullable(),
        retryAddress = readNullable(),
        location = readNullable(),
        generatedPdf = readBoolean(),
        readyToPublish = readBoolean(),
        declaredRisk = readNullable()?.let(DownloadRisk::valueOf),
        fileIdentity = if (version != LEGACY_VERSION) readNullable() else null,
        sourceTitle = if (version == VERSION || version == TITLE_VERSION) readNullable() else null,
        offlineLinkPending = if (version == VERSION) readBoolean() else false,
    )

    private fun DataInputStream.readNullable(): String? = if (readBoolean()) readUTF() else null

    private fun DataOutputStream.writeRecord(record: DownloadRecord) {
        writeUTF(record.id)
        writeUTF(record.name)
        writeUTF(record.mimeType)
        writeUTF(record.sourceHost)
        writeLong(record.createdAtMillis)
        writeLong(record.bytesDownloaded)
        writeLong(record.totalBytes ?: -1)
        writeUTF(record.state.name)
        writeNullable(record.sourceAddress)
        writeNullable(record.retryAddress)
        writeNullable(record.location)
        writeBoolean(record.generatedPdf)
        writeBoolean(record.readyToPublish)
        writeNullable(record.declaredRisk?.name)
        writeNullable(record.fileIdentity)
        writeNullable(record.sourceTitle)
        writeBoolean(record.offlineLinkPending)
    }

    private fun DataOutputStream.writeNullable(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeUTF(value)
    }

    private companion object {
        const val LEGACY_VERSION = "lemma-downloads-v1"
        const val IDENTITY_VERSION = "lemma-downloads-v2"
        const val TITLE_VERSION = "lemma-downloads-v3"
        const val VERSION = "lemma-downloads-v4"
    }
}
