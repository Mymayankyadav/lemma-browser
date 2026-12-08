// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.URLUtil
import org.lemma.browser.shell.R
import org.mozilla.geckoview.WebResponse
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal class BrowserDownloads(
    private val activity: Activity,
    private val owner: OwnerInteraction,
    private val privateMode: Boolean,
) {
    fun offer(response: WebResponse) {
        val body = response.body ?: return
        val mimeType = normalMimeType(response.headers["Content-Type"])
        val filename = guessDownloadName(response.uri, response.headers["Content-Disposition"], mimeType)
        val size = responseSize(response.headers["Content-Length"], response.headers["Content-Encoding"])
        val request = owner.begin { discard(body) } ?: return
        request.show(AlertDialog.Builder(activity)
            .setTitle(R.string.browser_download)
            .setMessage(activity.getString(R.string.browser_download_description, filename))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_save) { _, _ ->
                request.hide()
                val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) arrayOf(WRITE_EXTERNAL_STORAGE) else emptyArray()
                BrowserSystemActivity.permit(activity, permissions) { allowed ->
                    if (!allowed) request.cancel()
                    else request.finish {
                        val download = DownloadResponse(body, filename, mimeType, size)
                        if (privateMode) savePrivate(activity.applicationContext, download)
                        else DownloadController.forContext(activity).enqueue(response.uri, download)
                    }
                }
            }.create())
    }

    companion object {
        fun discard(body: InputStream?) {
            body?.let(::discardBody)
        }

        // An explicitly saved private file remains in the system folder without a personal history row.
        private fun savePrivate(context: Context, response: DownloadResponse) {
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
                Handler(Looper.getMainLooper()).post { downloadNotice(context, saved) }
            }
        }
    }
}

internal data class DownloadResponse(
    val body: InputStream,
    val name: String,
    val mimeType: String,
    val totalBytes: Long?,
)

internal fun retryDownload(address: String, prior: DownloadRecord): DownloadResponse {
    val original = URI(address)
    var uri = original
    repeat(6) {
        val connection = (uri.toURL().openConnection() as HttpURLConnection).apply {
            // Retry issues an explicit GET and lets the app's network security configuration validate TLS.
            // Gecko cookies, credentials and request bodies stay with the original browser response.
            requestMethod = "GET"
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        var streaming = false
        try {
            val code = connection.responseCode
            val disposition = connection.getHeaderField("Content-Disposition")
            if (code in 300..399) {
                val redirect = connection.getHeaderField("Location") ?: throw IOException("Missing download redirect")
                val target = downloadAddress(uri.resolve(redirect).toString())?.let(::URI)
                    ?: throw IOException("Invalid download redirect")
                if (!target.host.equals(original.host, ignoreCase = true) ||
                    (uri.scheme.equals("https", ignoreCase = true) && !target.scheme.equals("https", ignoreCase = true))) {
                    throw IOException("Download address changed")
                }
                uri = target
            } else {
                if (code !in 200..299 || code == HttpURLConnection.HTTP_PARTIAL) throw IOException("Download unavailable")
                val type = normalMimeType(connection.contentType ?: prior.mimeType)
                if (type == "text/html" && type != prior.mimeType) {
                    throw IOException("Download source returned a web page")
                }
                val suggested = guessDownloadName(uri.toString(), disposition, type)
                val name = if (disposition != null || downloadRisk(suggested, type) != null) suggested else prior.name
                val size = responseSize(connection.getHeaderField("Content-Length"), connection.contentEncoding)
                val body = object : FilterInputStream(connection.inputStream) {
                    private val closed = AtomicBoolean()
                    override fun close() {
                        if (!closed.compareAndSet(false, true)) return
                        try {
                            super.close()
                        } finally {
                            connection.disconnect()
                        }
                    }
                }
                streaming = true
                return DownloadResponse(body, name, type, size)
            }
        } finally {
            if (!streaming) connection.disconnect()
        }
    }
    throw IOException("Too many download redirects")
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
