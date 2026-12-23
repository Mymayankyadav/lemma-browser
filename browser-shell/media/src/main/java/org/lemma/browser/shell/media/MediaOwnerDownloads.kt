// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.widget.Toast
import org.lemma.browser.agent.media.webMediaAddress
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadResponse
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.safeFileName

/** Publish an already verified transfer through the owner download warning and Android Downloads. */
internal class MediaOwnerDownloads(
    private val activity: Activity,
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
            if (details.soundOnly) activity.getString(R.string.line_sound_size,
                android.text.format.Formatter.formatFileSize(activity, download.size)) else null,
            details.title, details.pageOrigin, details.licence).joinToString("\n")
        request.show(V12AlertBuilder(activity).setTitle(R.string.browser_download).setMessage(description)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                request.hide()
                val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) arrayOf(WRITE_EXTERNAL_STORAGE)
                    else emptyArray()
                BrowserSystemActivity.permit(activity, permissions) { allowed ->
                    if (!allowed || !authorized()) request.cancel()
                    else revalidate { live ->
                        val ownerStillAuthorizes = authorized()
                        if (live && ownerStillAuthorizes) request.finish { enqueue(download, name, details) }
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

    private fun enqueue(download: VerifiedMediaDownload, name: String, details: MediaDownloadDetails) {
        val context = activity.applicationContext
        val origin = webMediaAddress(download.address)?.let(::ruleOrigin)?.value ?: details.pageOrigin
        val response = DownloadResponse(download.body, name, download.mime, download.size, beforePublish = { location ->
            val metadata = details.record(context, location, origin)
            Runnable { metadata.delete() }
        })
        val controller = DownloadController.forContext(context)
        controller.enqueue(origin, response, repeatable = false, sourceSession = { null }, navigationRules = null)
        controller.requestNotifications(activity)
    }
}
