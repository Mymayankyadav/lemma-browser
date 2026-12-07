// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.URLUtil
import android.widget.Toast
import org.lemma.browser.shell.R
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors

internal class BrowserDownloads(private val activity: Activity, private val owner: OwnerInteraction) {
    fun offer(response: WebResponse) {
        val input = response.body ?: return
        val rawType = response.headers["Content-Type"]?.substringBefore(';')?.trim()
        val mimeType = rawType?.takeIf { it.contains('/') } ?: "application/octet-stream"
        val filename = safeFileName(URLUtil.guessFileName(response.uri, response.headers["Content-Disposition"], mimeType))
        val request = owner.begin { discard(input) } ?: return
        request.show(AlertDialog.Builder(activity)
            .setTitle(R.string.browser_download)
            .setMessage(activity.getString(R.string.browser_download_description, filename))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                request.hide()
                val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) arrayOf(WRITE_EXTERNAL_STORAGE) else emptyArray()
                BrowserSystemActivity.permit(activity, permissions) { allowed ->
                    if (allowed) request.finish { save(activity.applicationContext, input, filename, mimeType) }
                    else request.cancel()
                }
            }.create())
    }

    companion object {
        private val disk = Executors.newCachedThreadPool()
        private val ui = Handler(Looper.getMainLooper())

        fun discard(body: InputStream?) {
            if (body != null) disk.execute { runCatching { body.close() } }
        }

        private fun save(context: Context, body: InputStream, name: String, type: String) {
            disk.execute {
                val saved = runCatching {
                    body.use {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveScoped(context, it, name, type)
                        else saveLegacy(it, name)
                    }
                }.isSuccess
                ui.post {
                    val label = if (saved) R.string.browser_download_saved else R.string.browser_download_failed
                    Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                }
            }
        }

        @android.annotation.TargetApi(Build.VERSION_CODES.Q)
        private fun saveScoped(context: Context, body: InputStream, name: String, type: String) {
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }) ?: throw IOException("Could not create download")
            var published = false
            try {
                val out = resolver.openOutputStream(uri) ?: throw IOException("Could not open download")
                out.use { body.copyTo(it) }
                published = resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1
                if (!published) throw IOException("Could not publish download")
            } finally {
                if (!published) resolver.delete(uri, null, null)
            }
        }

        @Suppress("DEPRECATION")
        private fun saveLegacy(body: InputStream, name: String) {
            val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!root.isDirectory && !root.mkdirs()) throw IOException("Downloads folder unavailable")
            val base = name.substringBeforeLast('.', name)
            val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            var suffix = 0
            var path = File(root, name)
            while (!path.createNewFile()) path = File(root, "$base (${++suffix})$extension")
            var finished = false
            try {
                path.outputStream().use { body.copyTo(it) }
                finished = true
            } finally {
                if (!finished) path.delete()
            }
        }
    }
}

internal fun safeFileName(raw: String): String = raw
    .replace(Regex("[\\p{Cc}\\p{Cf}/\\\\:*?\"<>|]"), "_")
    .trim { it.isWhitespace() || it == '.' }
    .take(75)
    .ifEmpty { "download" }
