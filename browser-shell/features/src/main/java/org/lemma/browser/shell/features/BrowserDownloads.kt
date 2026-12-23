// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.URLUtil
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.GeckoSession
import java.io.IOException
import java.io.InputStream
import java.util.UUID

internal class BrowserDownloads(
    private val activity: Activity,
    private val owner: OwnerInteraction,
    private val privateMode: Boolean,
    private val sourceSession: (String) -> GeckoSession?,
    private val navigationRules: BrowserNavigationRules?,
) {
    init {
        if (!privateMode) DownloadRequestObserver.install(activity)
    }

    fun withOwner(activity: Activity, owner: OwnerInteraction) =
        BrowserDownloads(activity, owner, privateMode, sourceSession, navigationRules)

    fun offer(response: WebResponse, onSaved: ((DownloadRecord) -> Unit)? = null) {
        val body = response.body ?: return
        val repeatable = !privateMode && DownloadRequestObserver.confirmsGet(response)
        val download = response.downloadResponse(body)
        val request = owner.begin { discard(body) } ?: return
        val usePrivateSheet = privateMode && BrowserChromePreferences(activity).profileRoutingEnabled()
        fun save() {
            request.hide()
            val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) arrayOf(WRITE_EXTERNAL_STORAGE) else emptyArray()
            BrowserSystemActivity.permit(activity, permissions) { allowed ->
                if (!allowed) request.cancel()
                else request.finish {
                    // Both Private dialogs must bypass the durable Personal download controller.
                    if (privateMode) savePrivate(activity.applicationContext, download, usePrivateSheet)
                    else DownloadController.forContext(activity).let { controller ->
                        controller.enqueue(response.uri, download, repeatable, sourceSession, navigationRules) { result ->
                            val record = result.getOrNull()
                            if (record != null && onSaved != null) onSaved(record) else controller.finishNotice(result)
                        }
                        // Saving proceeds even if the independent notification request is denied.
                        controller.requestNotifications(activity)
                    }
                }
            }
        }
        if (BrowserChromePreferences(activity).lineLook) {
            request.show(activity.lineSave(download, privateMode, request::cancel, ::save))
        } else if (usePrivateSheet) {
            val details = PrivateSaveDetails(download.name, download.totalBytes, download.mimeType.startsWith("image/"))
            request.show(PrivateSaveSheet.create(activity, details, request::cancel, ::save))
        } else {
            request.show(V12AlertBuilder(activity)
                .setTitle(R.string.browser_download)
                .setMessage(activity.getString(R.string.browser_download_description, download.name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.browser_save) { _, _ -> save() }.create())
        }
    }

    companion object {
        fun discard(body: InputStream?) {
            body?.let(::discardBody)
        }

        // An explicitly saved private file remains in the system folder without a personal history row.
        private fun savePrivate(context: Context, response: DownloadResponse, usePrivateSheet: Boolean) {
            downloadWorkers.execute {
                val saved = runCatching {
                    response.body.use { source ->
                        val pending = DownloadFiles(context).create(UUID.randomUUID().toString(), response.name, response.mimeType)
                        try {
                            pending.output().use { source.copyTo(it) }
                            pending.publish()
                        } catch (error: Exception) {
                            runCatching { pending.discard() }
                            throw error
                        }
                    }
                }.isSuccess
                Handler(Looper.getMainLooper()).post {
                    if (saved && usePrivateSheet) android.widget.Toast.makeText(context, R.string.b49_saved_to_downloads, android.widget.Toast.LENGTH_SHORT).show()
                    else downloadNotice(context, saved)
                }
            }
        }
    }
}

internal data class DownloadResponse(
    val body: InputStream,
    val name: String,
    val mimeType: String,
    val totalBytes: Long?,
    val sourceHost: String? = null,
    val statusCode: Int = 200,
    val headers: Map<String, String> = emptyMap(),
    val address: String? = null,
    val beforePublish: BeforeDownloadPublish? = null,
    val documentUri: Uri? = null,
)

internal fun WebResponse.downloadResponse(stream: InputStream): DownloadResponse {
    val mime = normalMimeType(headers["Content-Type"])
    return DownloadResponse(stream, guessDownloadName(uri, headers["Content-Disposition"], mime), mime,
        responseSize(headers["Content-Length"], headers["Content-Encoding"]),
        statusCode = statusCode, headers = headers, address = downloadAddress(uri))
}

internal fun retryDownloadResponse(response: WebResponse, prior: DownloadRecord, body: InputStream): DownloadResponse {
    if (response.statusCode !in 200..299 && !(response.uri.startsWith("blob:") && response.statusCode == 0)) {
        throw IOException("Download unavailable")
    }
    val type = normalMimeType(response.headers["Content-Type"] ?: prior.mimeType)
    if (type == "text/html" && type != prior.mimeType) throw IOException("The source returned a web page")
    val disposition = response.headers["Content-Disposition"]
    val suggested = guessDownloadName(response.uri, disposition, type)
    val name = if (disposition != null || downloadRisk(suggested, type) != null) suggested else prior.name
    val host = geckoWebAddress(response.uri.removePrefix("blob:"))?.host ?: throw IOException("Invalid download source")
    return DownloadResponse(body, name, type,
        responseSize(response.headers["Content-Length"], response.headers["Content-Encoding"]), host,
        response.statusCode, response.headers, downloadAddress(response.uri))
}

private fun responseSize(length: String?, encoding: String?): Long? =
    if (encoding.isNullOrBlank() || encoding.equals("identity", ignoreCase = true))
        length?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
    else null

private fun guessDownloadName(address: String, disposition: String?, type: String): String {
    val original = URLUtil.guessFileName(address, disposition, null)
    val typed = if (downloadRisk(original, "") != null) original else URLUtil.guessFileName(address, disposition, type)
    return downloadFileName(typed)
}

internal fun downloadFileName(raw: String): String {
    val cleaned = cleanFileName(raw)
    val extension = cleaned.substringAfterLast('.', "").takeIf { it.length in 1..12 }
    if (extension != null && cleaned.length > 75) {
        return cleaned.substringBeforeLast('.').take(74 - extension.length).trimEnd() + "." + extension
    }
    return safeFileName(cleaned)
}

internal fun safeFileName(raw: String): String = cleanFileName(raw).take(75).ifEmpty { "download" }

private fun cleanFileName(raw: String): String = raw
    .replace(Regex("[\\p{Cc}\\p{Cf}/\\\\:*?\"<>|]"), "_")
    .trim { it.isWhitespace() || it == '.' }
