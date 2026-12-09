// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.URLUtil
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.safeFileName
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/** Publishes the original Gecko stream in the same system Downloads collection as manual tabs. */
internal class MiniDownloads(
    private val activity: Activity,
    private val owner: OwnerInteraction,
    private val onSaved: (SavedDownload) -> Unit,
) {
    data class SavedDownload(val uri: Uri?, val type: String)

    fun offer(response: WebResponse) {
        val input = response.body ?: return
        val type = response.headers["Content-Type"]?.substringBefore(';')?.trim()
            ?.takeIf { it.contains('/') } ?: "application/octet-stream"
        val name = safeFileName(URLUtil.guessFileName(response.uri, response.headers["Content-Disposition"], type))
        val request = owner.begin { BrowserDownloads.discard(input) } ?: return
        request.show(AlertDialog.Builder(activity)
            .setTitle(R.string.browser_download)
            .setMessage(activity.getString(R.string.browser_download_description, name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                request.hide()
                val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    arrayOf(WRITE_EXTERNAL_STORAGE)
                } else emptyArray()
                BrowserSystemActivity.permit(activity, permissions) { granted ->
                    if (granted) request.finish { save(input, name, type) }
                    else request.cancel()
                }
            }.create())
    }

    fun open(download: SavedDownload) {
        val intent = download.uri?.let { uri ->
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, download.type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } ?: Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.mini_open_download_failed, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, R.string.mini_open_download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun save(input: InputStream, name: String, type: String) {
        val context = activity.applicationContext
        val recipient = WeakReference(this)
        disk.execute {
            val result = runCatching {
                input.use { stream ->
                    val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        saveScoped(context, stream, name, type)
                    } else saveLegacy(context, stream, name, type)
                    SavedDownload(uri, type)
                }
            }
            main.post {
                result.onSuccess { recipient.get()?.onSaved?.invoke(it) }
                    .onFailure { Toast.makeText(context, R.string.browser_download_failed, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private companion object {
        val disk = Executors.newCachedThreadPool()
        val main = Handler(Looper.getMainLooper())

        @android.annotation.TargetApi(Build.VERSION_CODES.Q)
        fun saveScoped(context: Context, stream: InputStream, name: String, type: String): Uri {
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
                out.use { stream.copyTo(it) }
                published = resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }, null, null) == 1
                if (!published) throw IOException("Could not publish download")
                return uri
            } finally {
                if (!published) resolver.delete(uri, null, null)
            }
        }

        @Suppress("DEPRECATION")
        fun saveLegacy(context: Context, stream: InputStream, name: String, type: String): Uri? {
            val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!root.isDirectory && !root.mkdirs()) throw IOException("Downloads folder unavailable")
            val base = name.substringBeforeLast('.', name)
            val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            var suffix = 0
            var file = File(root, name)
            while (!file.createNewFile()) file = File(root, "$base (${++suffix})$extension")
            try {
                file.outputStream().use { stream.copyTo(it) }
            } catch (failure: Exception) {
                file.delete()
                throw failure
            }
            val manager = context.getSystemService(DownloadManager::class.java)
            return runCatching {
                val id = checkNotNull(manager).addCompletedDownload(
                    file.name, file.name, true, type, file.path, file.length(), false,
                )
                manager.getUriForDownloadedFile(id)
            }.getOrNull()
        }
    }
}
