// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import org.lemma.browser.agent.media.verifiedMediaSuffix
import org.lemma.browser.agent.media.webMediaAddress
import org.lemma.browser.agent.media.MAX_STAGED_MEDIA_BYTES
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

internal class VerifiedMediaDownload(
    val address: String, val filename: String, val mime: String, val size: Long, val body: InputStream,
)

internal class MediaDownloadTransfer(
    private val activity: Activity,
    private val disk: Executor,
    private val details: MediaDownloadDetails,
    private val siteOffered: Boolean,
    private val current: () -> Boolean,
    private val permittedDestination: (URI) -> Boolean,
    private val send: (JSONObject) -> Unit,
    private val complete: (VerifiedMediaDownload?) -> Unit,
) {
    private val settled = AtomicBoolean()
    private val handler = Handler(Looper.getMainLooper())
    private val stalled = Runnable { finish(false) }
    private var path: File? = null
    private var output: OutputStream? = null
    private var source: URI? = null
    private var mime = ""
    private var bytes = 0L
    private var request = -1L

    fun awaitFirstReply(id: Long) {
        request = id
        if (!settled.get()) refreshDeadline()
    }

    fun cancel() = finish(false)

    private fun refreshDeadline() {
        handler.removeCallbacks(stalled)
        handler.postDelayed(stalled, 30_000L)
    }

    fun receive(reply: JSONObject): Boolean {
        if (settled.get()) return true
        request = reply.optLong("request", request)
        if (!current() || !reply.optBoolean("resource")) {
            finish(false)
            return true
        }
        refreshDeadline()
        return when (reply.optString("phase")) {
            "start" -> {
                val address = webMediaAddress(reply.optString("url"))
                val type = reply.optString("mime").take(256)
                if (address == null || !permittedDestination(address)) { finish(false); return true }
                disk.execute {
                    val started = runCatching {
                        check(!settled.get() && output == null)
                        val staged = File.createTempFile("owner-media-", ".part", activity.cacheDir)
                        path = staged
                        output = staged.outputStream()
                        source = address
                        mime = type
                    }.isSuccess
                    if (!started) activity.runOnUiThread { finish(false) }
                }
                false
            }
            "redirect" -> {
                val redirect = webMediaAddress(reply.optString("url"))
                signal("b36-resource-redirect", redirect?.let(permittedDestination) == true)
                false
            }
            "chunk" -> {
                val encoded = reply.optString("data")
                disk.execute {
                    val written = runCatching {
                        check(!settled.get() && encoded.length <= 350_000)
                        val chunk = Base64.decode(encoded, Base64.NO_WRAP)
                        bytes += chunk.size
                        check(bytes <= MAX_STAGED_MEDIA_BYTES)
                        checkNotNull(output).write(chunk)
                    }.isSuccess
                    activity.runOnUiThread {
                        if (written && !settled.get() && current()) signal("b36-resource-ack")
                        else finish(false)
                    }
                }
                false
            }
            "end" -> { finish(reply.optBoolean("ok")); true }
            else -> { finish(false); true }
        }
    }

    private fun finish(success: Boolean) {
        if (!settled.compareAndSet(false, true)) return
        handler.removeCallbacks(stalled)
        if (!success && request >= 0) signal("b36-resource-cancel")
        disk.execute {
            val file = path
            val response = runCatching {
                output?.close()
                val address = checkNotNull(source)
                check(success && file != null && file.length() == bytes)
                val extension = checkNotNull(verifiedMediaSuffix(file, address, mime, siteOffered))
                val filename = safeMediaLabel(details.title).replace(Regex("[^A-Za-z0-9 ._-]"), "_")
                    .trim('.', ' ').take(60).ifBlank { "media" }
                val audio = if (details.soundOnly) {
                    check(details.video && !siteOffered)
                    SoundOnly.extract(file, extension)
                } else null
                val saved = audio?.file ?: file
                val suffix = audio?.suffix ?: extension
                try {
                    if (audio != null) check(file.delete())
                    val type = mediaDownloadMime(suffix, details.video && audio == null)
                    val size = if (audio != null) saved.length() else bytes
                    val input = object : FileInputStream(saved) {
                        override fun close() { try { super.close() } finally { saved.delete() } }
                    }
                    VerifiedMediaDownload(address.toASCIIString(), "$filename.$suffix", type, size, input)
                } catch (failure: Throwable) {
                    saved.delete()
                    throw failure
                }
            }.getOrNull()
            if (response == null) file?.delete()
            activity.runOnUiThread { complete(response) }
        }
    }

    private fun signal(operation: String, approved: Boolean? = null) {
        send(JSONObject().put("operation", operation).put("request", request).put("approved", approved))
    }
}
