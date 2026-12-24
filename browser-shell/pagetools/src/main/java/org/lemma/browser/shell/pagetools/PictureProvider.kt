// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID

/** A single short-lived, read-granted PNG. No path, title, URL or file on disk. */
class PictureProvider : ContentProvider() {
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun getType(uri: Uri): String? = MIME.takeIf { data(uri) != null }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor? {
        val image = data(uri) ?: return null
        val columns = listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE).filter { projection == null || it in projection }
        return MatrixCursor(columns.toTypedArray()).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) image.size else NAME })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val image = data(uri)?.takeIf { mode == "r" } ?: throw FileNotFoundException()
        return openPipeHelper(uri, MIME, null, image) { descriptor, _, _, _, bytes ->
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { it.write(bytes) } }
        }
    }

    companion object {
        private const val MIME = "image/png"
        private const val NAME = "Lemma.png"
        private const val LIFETIME = 5 * 60_000L
        private class Grant(val uri: Uri, val data: ByteArray, val until: Long)
        @Volatile private var current: Grant? = null
        private fun data(uri: Uri) = current?.takeIf { it.uri == uri && SystemClock.elapsedRealtime() < it.until }?.data

        internal fun share(activity: Activity, png: ByteArray): Boolean {
            val uri = Uri.Builder().scheme("content").authority(activity.packageName + ".lemma-picture")
                .appendPath(UUID.randomUUID().toString()).appendPath(NAME).build()
            val context = activity.applicationContext
            val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
            current?.let { context.revokeUriPermission(it.uri, read) }
            current = Grant(uri, png, SystemClock.elapsedRealtime() + LIFETIME)
            fun expire() {
                if (current?.uri == uri) current = null
                context.revokeUriPermission(uri, read)
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = MIME
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(NAME, uri)
                addFlags(read)
            }
            return try {
                activity.startActivity(Intent.createChooser(send, null))
                Handler(Looper.getMainLooper()).postDelayed(::expire, LIFETIME)
                true
            } catch (_: RuntimeException) {
                expire()
                false
            }
        }
    }
}
