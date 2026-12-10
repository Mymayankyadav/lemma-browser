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
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Grants access to a camera JPEG, an owner-copied PNG or an explicitly shared legacy download. */
class CameraCaptureProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri.pathSegments.firstOrNull() == "downloads") {
            if (mode != "r") throw FileNotFoundException()
            val grant = downloadGrant(uri) ?: throw FileNotFoundException()
            val file = downloadFile(grant) ?: throw FileNotFoundException()
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                if (!LegacyDownloadFile.matchesOpened(File("/proc/self/fd/${descriptor.fd}"), grant.identity)) {
                    throw FileNotFoundException()
                }
                return descriptor
            } catch (error: Exception) {
                descriptor.close()
                throw FileNotFoundException("The saved download changed")
            }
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
        if (uri.pathSegments.firstOrNull() == "downloads") downloadGrant(uri)?.takeIf { downloadFile(it) != null }?.type
        else uri.pathSegments.singleOrNull()?.takeIf(fileName::matches)?.let {
            if (it.endsWith(".png")) "image/png" else "image/jpeg"
        }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? {
        val file = downloadGrant(uri)?.let(::downloadFile) ?: return null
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

    private data class DownloadGrant(val name: String, val identity: String, val type: String)

    private fun downloadGrant(uri: Uri): DownloadGrant? {
        val app = context ?: return null
        val path = uri.pathSegments
        if (path.size != 2 || path[0] != "downloads" || !grantId.matches(path[1])) return null
        return runCatching {
            val stored = downloadGrants(app).getString("grant:${path[1]}", null) ?: return null
            val fields = JSONObject(stored)
            DownloadGrant(fields.getString("name"), fields.getString("identity"), fields.getString("type"))
        }.getOrNull()
    }

    private fun downloadFile(grant: DownloadGrant): File? = runCatching {
        legacyDownloadChild(grant.name)?.takeIf { LegacyDownloadFile.matches(it, grant.identity) }
    }.getOrNull()

    companion object {
        private val fileName = Regex("capture-[0-9]+[.](?:jpg|png)")
        private val grantId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private fun directory(context: Context) = File(context.cacheDir, "lemma-camera")
        private fun downloadGrants(context: Context) = context.getSharedPreferences("lemma-download-grants", Context.MODE_PRIVATE)

        internal fun create(context: Context): File = create(context, ".jpg")

        internal fun createPng(context: Context): File = create(context, ".png")

        private fun create(context: Context, suffix: String): File {
            val parent = directory(context)
            if (!parent.isDirectory && !parent.mkdirs()) throw FileNotFoundException()
            return File.createTempFile("capture-", suffix, parent)
        }

        internal fun uri(context: Context, file: File): Uri = Uri.Builder()
            .scheme("content").authority("${context.packageName}.lemma-camera").appendPath(file.name).build()

        @JvmName("downloadUri")
        internal fun downloadUri(context: Context, recordId: String, file: File, type: String, identity: String): Uri {
            require(legacyDownloadChild(file.name) == file.canonicalFile && LegacyDownloadFile.matches(file, identity))
            val bindings = downloadGrants(context)
            val encoded = JSONObject().put("name", file.name).put("identity", identity)
                .put("type", normalMimeType(type)).toString()
            val existing = bindings.getString("record:$recordId", null)
            val id = if (existing != null && bindings.getString("grant:$existing", null) == encoded) existing else {
                val created = UUID.randomUUID().toString()
                if (!bindings.edit().putString("grant:$created", encoded).putString("record:$recordId", created).commit()) {
                    throw FileNotFoundException("Could not retain download access")
                }
                created
            }
            return Uri.Builder().scheme("content").authority("${context.packageName}.lemma-camera")
                .appendPath("downloads").appendPath(id).build()
        }
    }
}
