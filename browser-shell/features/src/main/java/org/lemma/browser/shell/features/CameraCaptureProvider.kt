// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Grants access to a single camera JPEG or an explicitly shared legacy download. */
class CameraCaptureProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri.pathSegments.firstOrNull() == "downloads") {
            if (mode != "r") throw FileNotFoundException()
            return ParcelFileDescriptor.open(downloadFile(uri) ?: throw FileNotFoundException(),
                ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val app = context ?: throw FileNotFoundException()
        val name = uri.pathSegments.singleOrNull()?.takeIf(fileName::matches) ?: throw FileNotFoundException()
        val file = File(directory(app), name)
        if (!file.isFile) throw FileNotFoundException()
        val flags = when (mode) {
            "r" -> ParcelFileDescriptor.MODE_READ_ONLY
            "w", "wt" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
            "rw", "rwt" -> ParcelFileDescriptor.MODE_READ_WRITE or
                if (mode == "rwt") ParcelFileDescriptor.MODE_TRUNCATE else 0
            else -> throw FileNotFoundException()
        }
        return ParcelFileDescriptor.open(file, flags)
    }

    override fun getType(uri: Uri): String? =
        if (uri.pathSegments.firstOrNull() == "downloads") normalMimeType(uri.getQueryParameter("type"))
        else "image/jpeg"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? {
        val file = downloadFile(uri) ?: return null
        val columns = projection?.toList().orEmpty().ifEmpty { listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE) }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                }
            })
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    private fun downloadFile(uri: Uri): File? {
        val path = uri.pathSegments
        if (path.size != 2 || path[0] != "downloads" || path[1].startsWith('.')) return null
        return legacyDownloadChild(path[1])?.takeIf(File::isFile)
    }

    companion object {
        private val fileName = Regex("capture-[0-9]+[.]jpg")
        private fun directory(context: Context) = File(context.cacheDir, "lemma-camera")

        internal fun create(context: Context): File {
            val parent = directory(context)
            if (!parent.isDirectory && !parent.mkdirs()) throw FileNotFoundException()
            return File.createTempFile("capture-", ".jpg", parent)
        }

        internal fun uri(context: Context, file: File): Uri = Uri.Builder()
            .scheme("content").authority("${context.packageName}.lemma-camera").appendPath(file.name).build()

        internal fun downloadUri(context: Context, file: File, type: String): Uri = Uri.Builder()
            .scheme("content").authority("${context.packageName}.lemma-camera").appendPath("downloads")
            .appendPath(file.name).appendQueryParameter("type", type).build()
    }
}
