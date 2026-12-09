// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.annotation.TargetApi
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.AtomicFile
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.safeFileName
import java.io.File
import java.io.InputStream
import java.util.concurrent.Executor

/** Publish an already verified transfer through the owner download warning and Android Downloads. */
internal class MediaOwnerDownloads(
    private val activity: Activity,
    private val disk: Executor,
    canPresent: () -> Boolean,
) {
    private val owner = OwnerInteraction(secureDialogs = false, canPresent = canPresent)

    fun offer(
        download: VerifiedMediaDownload,
        details: MediaDownloadDetails,
        authorized: () -> Boolean,
        revalidate: ((Boolean) -> Unit) -> Unit,
    ) {
        val input = download.body
        if (!authorized()) {
            BrowserDownloads.discard(input)
            return
        }
        val name = safeFileName(download.filename)
        val request = owner.begin { BrowserDownloads.discard(input) } ?: return
        val description = listOfNotNull(activity.getString(R.string.browser_download_description, name),
            details.title, details.pageOrigin, details.licence).joinToString("\n")
        request.show(AlertDialog.Builder(activity).setTitle(R.string.browser_download).setMessage(description)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                request.hide()
                val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) arrayOf(WRITE_EXTERNAL_STORAGE)
                    else emptyArray()
                BrowserSystemActivity.permit(activity, permissions) { allowed ->
                    if (!allowed || !authorized()) request.cancel()
                    else revalidate { live ->
                        val ownerStillAuthorizes = authorized()
                        if (live && ownerStillAuthorizes) request.finish { publish(download.address, input, name, download.mime, details) }
                        else {
                            if (request.pending && ownerStillAuthorizes) {
                                Toast.makeText(activity, R.string.browser_media_unavailable, Toast.LENGTH_SHORT).show()
                            }
                            request.cancel()
                        }
                    }
                }
            }.create())
    }

    fun cancel() { owner.cancel() }

    private fun publish(address: String, input: InputStream, name: String, type: String, details: MediaDownloadDetails) {
        val context = activity.applicationContext
        disk.execute {
            val saved = runCatching {
                input.use { body ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveScoped(context, body, name, type) {
                        details.record(context, it, address)
                    } else saveLegacy(context, body, name, type) { details.record(context, it, address) }
                }
            }.isSuccess
            activity.runOnUiThread {
                Toast.makeText(context, if (saved) R.string.browser_download_saved else R.string.browser_download_failed,
                    Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@TargetApi(Build.VERSION_CODES.Q)
private fun saveScoped(context: Context, body: InputStream, name: String, type: String, record: (String) -> AtomicFile) {
    val resolver = context.contentResolver
    val destination = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, type)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }))
    var metadata: AtomicFile? = null
    try {
        checkNotNull(resolver.openOutputStream(destination)).use { body.copyTo(it) }
        metadata = record(destination.toString())
        check(resolver.update(destination, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1)
    } catch (failure: Exception) {
        metadata?.delete()
        resolver.delete(destination, null, null)
        throw failure
    }
}

@Suppress("DEPRECATION")
private fun saveLegacy(context: Context, body: InputStream, name: String, type: String, record: (String) -> AtomicFile) {
    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    check(downloads.isDirectory || downloads.mkdirs())
    val base = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.')
    var index = 0
    var file = File(downloads, name)
    while (!file.createNewFile()) file = File(downloads, "$base (${++index}).$extension")
    var metadata: AtomicFile? = null
    try {
        file.outputStream().use { body.copyTo(it) }
        metadata = record(file.toURI().toString())
        val manager = context.getSystemService(DownloadManager::class.java)
        check(manager.addCompletedDownload(file.name, file.name, true, type, file.path, file.length(), true) >= 0)
    } catch (failure: Exception) {
        metadata?.delete()
        file.delete()
        throw failure
    }
}
