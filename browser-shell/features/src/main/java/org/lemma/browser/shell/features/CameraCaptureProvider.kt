// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/** Grants an external camera access to a single temporary JPEG selected by the owner. */
class CameraCaptureProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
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

    override fun getType(uri: Uri) = "image/jpeg"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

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
    }
}
