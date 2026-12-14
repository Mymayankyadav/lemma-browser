// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.annotation.TargetApi
import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal class DownloadFiles(private val context: Context) {
    data class Saved(val location: String, val name: String, val fileIdentity: String? = null)
    interface Pending {
        val location: String
        val fileIdentity: String? get() = null
        fun output(offset: Long = 0): OutputStream
        fun snapshotIdentity(): String? = fileIdentity
        @Throws(IOException::class)
        fun publish(): Saved = publish(null)
        @Throws(IOException::class)
        fun publish(beforePublish: BeforeDownloadPublish?): Saved
        fun discard()
    }

    private val resolver get() = context.contentResolver

    fun create(id: String, name: String, mime: String): Pending =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) createScoped(name, mime)
        else createLegacy(id, name)

    fun document(uri: Uri, name: String): Pending {
        require(DocumentsContract.isDocumentUri(context, uri))
        return object : Pending {
            override val location = uri.toString()
            override fun output(offset: Long): OutputStream {
                require(offset == 0L)
                return resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open document")
            }
            override fun publish(beforePublish: BeforeDownloadPublish?): Saved {
                check(beforePublish == null)
                val displayName = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()
                return Saved(location, displayName?.let(::downloadFileName) ?: name)
            }
            override fun discard() { DocumentsContract.deleteDocument(resolver, uri) }
        }
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun createScoped(name: String, mime: String): Pending {
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: throw IOException("Could not create download")
        return scoped(uri, name)
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun scoped(uri: Uri, name: String): Pending {
        return object : Pending {
            override val location = uri.toString()
            override fun output(offset: Long): OutputStream {
                if (offset == 0L) return resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open download")
                val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Could not open pending download")
                try {
                    if (descriptor.statSize != offset) throw IOException("Pending download length changed")
                    return ParcelFileDescriptor.AutoCloseOutputStream(descriptor).also { it.channel.position(offset) }
                } catch (error: Exception) {
                    descriptor.close()
                    throw error
                }
            }
            override fun publish(beforePublish: BeforeDownloadPublish?): Saved {
                publishDownload(location, beforePublish) {
                    val published = resolver.update(uri, ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }, null, null) == 1
                    if (!published) throw IOException("Could not publish download")
                }
                val savedName = runCatching {
                    resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull() ?: name
                return Saved(location, savedName)
            }
            override fun discard() {
                resolver.delete(uri, null, null)
            }
        }
    }

    private fun createLegacy(id: String, name: String): Pending {
        val root = legacyDownloadsDirectory()
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("Downloads folder unavailable")
        val partial = File(root, ".lemma-download-$id.pending")
        if (!partial.createNewFile()) throw IOException("Could not create download")
        return legacy(partial, name)
    }

    @JvmName("legacyPending")
    internal fun legacy(partial: File, name: String, expectedIdentity: String? = null): Pending {
        return object : Pending {
            override val location = Uri.fromFile(partial).toString()
            override var fileIdentity = expectedIdentity ?: LegacyDownloadFile.identity(partial)
                private set
            private var writing: File? = null

            override fun snapshotIdentity(): String = writing?.let(LegacyDownloadFile::identityOpened) ?: fileIdentity

            override fun output(offset: Long): OutputStream {
                // Open without create or truncate. Verify and write through the same descriptor.
                val descriptor = ParcelFileDescriptor.open(partial, ParcelFileDescriptor.MODE_READ_WRITE)
                val opened = File("/proc/self/fd/${descriptor.fd}")
                try {
                    if (!LegacyDownloadFile.matchesOpened(opened, fileIdentity) ||
                        offset > 0 && descriptor.statSize != offset) throw IOException("Pending download changed")
                    val stream = object : ParcelFileDescriptor.AutoCloseOutputStream(descriptor) {
                        private var closed = false
                        override fun close() {
                            if (closed) return
                            closed = true
                            try { fileIdentity = LegacyDownloadFile.identityOpened(opened) }
                            finally {
                                writing = null
                                super.close()
                            }
                        }
                    }
                    if (offset == 0L) stream.channel.truncate(0)
                    stream.channel.position(offset)
                    writing = opened
                    return stream
                } catch (error: Exception) {
                    descriptor.close()
                    throw error
                }
            }

            override fun publish(beforePublish: BeforeDownloadPublish?): Saved {
                val identity = fileIdentity
                if (!LegacyDownloadFile.matches(partial, identity)) throw IOException("Pending download changed")
                val base = name.substringBeforeLast('.', name)
                val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
                var suffix = 0
                var file = File(partial.parentFile, name)
                while (!file.createNewFile()) file = File(partial.parentFile, "$base (${++suffix})$extension")
                val finalLocation = Uri.fromFile(file).toString()
                val reservation = LegacyDownloadFile.identity(file)
                try {
                    publishDownload(finalLocation, beforePublish) {
                        if (!LegacyDownloadFile.matches(file, reservation)) throw IOException("Download destination changed")
                        Files.move(partial.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                        if (!LegacyDownloadFile.matches(file, identity)) throw IOException("Published download changed")
                    }
                } catch (error: Exception) {
                    LegacyDownloadFile.delete(file, reservation)
                    throw error
                }
                return Saved(finalLocation, file.name, identity)
            }
            override fun discard() {
                LegacyDownloadFile.delete(partial, fileIdentity)
            }
        }
    }

    fun recoverInterrupted(record: DownloadRecord): DownloadRecord {
        val location = record.location
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val recovered = mediaUri(location)?.let { publishedRecord(record, it) }
            if (recovered != null) return recovered
        }
        if (record.readyToPublish) return record.copy(state = DownloadState.FAILED)
        discardUnpublished(record)
        return record.copy(state = DownloadState.FAILED, location = null)
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun publishedRecord(record: DownloadRecord, uri: Uri): DownloadRecord? {
        val columns = arrayOf(MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE)
        return resolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.getInt(0) != 0) null
            else {
                val size = cursor.getLong(2)
                record.copy(name = cursor.getString(1), bytesDownloaded = size, totalBytes = size,
                    state = DownloadState.COMPLETE, retryAddress = null, readyToPublish = false)
            }
        }
    }

    fun discardUnpublished(record: DownloadRecord) {
        documentUri(record.location)?.let {
            DocumentsContract.deleteDocument(resolver, it)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaUri(record.location)?.let { resolver.delete(it, "${MediaStore.Downloads.IS_PENDING} = 1", null) }
        } else {
            legacyPartial(record)?.let { LegacyDownloadFile.delete(it, record.fileIdentity) }
        }
    }

    fun republish(record: DownloadRecord): Pending? {
        if (!record.readyToPublish) return null
        documentUri(record.location)?.let { return it.takeIf(::readable)?.let { uri -> document(uri, record.name) } }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaUri(record.location)?.takeIf {
                try { readable(it) } catch (_: FileNotFoundException) { false }
            }?.let { scoped(it, record.name) }
        } else {
            legacyPartial(record)?.takeIf { it.isFile && it.length() == record.bytesDownloaded }
                ?.let { legacy(it, record.name, record.fileIdentity) }
        }
    }

    private fun legacyPartial(record: DownloadRecord): File? =
        legacyFileUri(record.location)?.takeIf { it.name == ".lemma-download-${record.id}.pending" }

    fun uri(record: DownloadRecord): Uri? {
        if (record.state != DownloadState.COMPLETE) return null
        documentUri(record.location)?.let { return it }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) mediaUri(record.location)
        else legacyFileUri(record.location)?.takeIf { LegacyDownloadFile.matches(it, record.fileIdentity) }
            ?.let { CameraCaptureProvider.downloadUri(context, record.id, it, record.mimeType, checkNotNull(record.fileIdentity)) }
    }

    fun readable(uri: Uri): Boolean = resolver.openFileDescriptor(uri, "r")?.use { true } ?: false

    fun delete(record: DownloadRecord): Boolean {
        if (record.state != DownloadState.COMPLETE) return false
        documentUri(record.location)?.let { return DocumentsContract.deleteDocument(resolver, it) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val file = legacyFileUri(record.location) ?: return false
            return LegacyDownloadFile.delete(file, record.fileIdentity)
        }
        val uri = mediaUri(record.location) ?: return false
        return resolver.delete(uri, null, null) > 0 || try {
            !readable(uri)
        } catch (_: FileNotFoundException) {
            true
        }
    }

    private fun mediaUri(location: String?): Uri? = location?.let(Uri::parse)?.takeIf {
        it.scheme == "content" && it.authority == "media" &&
            it.pathSegments.size == 3 && it.pathSegments[1] == "downloads" &&
            it.lastPathSegment?.toLongOrNull()?.let { id -> id >= 0 } == true
    }

    private fun documentUri(location: String?): Uri? = location?.let(Uri::parse)?.takeIf {
        it.scheme == "content" && DocumentsContract.isDocumentUri(context, it)
    }

    private fun legacyFileUri(location: String?): File? {
        val uri = location?.let(Uri::parse) ?: return null
        val path = uri.path ?: return null
        if (uri.scheme != "file" || uri.authority.orEmpty().isNotEmpty()) return null
        val file = legacyDownloadChild(File(path).name) ?: return null
        return file.takeIf { File(path).canonicalFile == file }
    }
}

@Suppress("DEPRECATION")
internal fun legacyDownloadsDirectory(): File =
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile

internal fun legacyDownloadChild(name: String): File? {
    if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\\' in name || '\u0000' in name) return null
    val root = legacyDownloadsDirectory()
    val child = File(root, name)
    return child.takeIf { it.canonicalFile == child }
}

internal fun DownloadRecord.openWarning(context: Context): String? {
    val label = when (risk) {
        DownloadRisk.APK -> R.string.library_risk_apk
        DownloadRisk.SCRIPT -> R.string.library_risk_script
        null -> return null
    }
    val host = sourceHost.ifBlank { context.getString(R.string.library_unknown_source) }
    return name + "\n" + context.getString(R.string.library_item_details, context.getString(label), host)
}

internal fun openDownload(activity: Activity, record: DownloadRecord, uri: Uri, action: DownloadFileAction): Boolean {
    if (activity.isFinishing || activity.isDestroyed) return false
    if (action == DownloadFileAction.OPEN && activity !is BrowserSystemActivity &&
        BrowserChromePreferences(activity).v12Look && record.isPdf && record.risk == null &&
        showV12DownloadPreview(activity, record, uri) { openDownload(activity, record, uri, DownloadFileAction.OPEN_WITH) }) {
        return true
    }
    if (action == DownloadFileAction.SHOW_IN_FOLDER) {
        return launchDownloadIntent(activity, Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) ||
            launchDownloadIntent(activity, Intent(Intent.ACTION_VIEW, DocumentsContract.buildRootUri(
                "com.android.providers.downloads.documents", "downloads",
            )))
    }
    val type = when {
        record.risk == DownloadRisk.APK -> "application/vnd.android.package-archive"
        record.isPdf && record.risk == null -> "application/pdf"
        else -> record.mimeType
    }
    val target = when (action) {
        DownloadFileAction.OPEN, DownloadFileAction.OPEN_WITH -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        DownloadFileAction.SHARE -> Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        else -> return false
    }.apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri(record.name, uri)
    }
    val intent = when (action) {
        DownloadFileAction.OPEN_WITH -> Intent.createChooser(target, activity.getString(R.string.browser_download_open_with))
        DownloadFileAction.SHARE -> Intent.createChooser(target, activity.getString(R.string.browser_download_share))
        else -> target
    }
    return launchDownloadIntent(activity, intent)
}

private fun launchDownloadIntent(activity: Activity, intent: Intent): Boolean = try {
    activity.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
