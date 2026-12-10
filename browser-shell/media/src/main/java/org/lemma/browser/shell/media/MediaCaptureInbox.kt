// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

@ConsistentCopyVisibility
data class MediaMoment internal constructor(
    val title: String,
    val pageUrl: String,
    val frameUrl: String,
    val seconds: Double,
    val thumbnailJpeg: String,
    internal val kind: String,
    internal val ordinal: Int,
    internal val domId: String,
    internal val sourceId: String,
) {
    internal fun seekRequest() = JSONObject().put("frame", frameUrl).put("seconds", seconds)
        .put("kind", kind).put("ordinal", ordinal).put("domId", domId).put("sourceId", sourceId)
}

/** Owner-only records are stored atomically and retained locally across browser restarts. */
internal class MediaCaptureInbox(context: Context) {
    private val directory = File(context.noBackupFilesDir, "media-capture-inbox")

    fun store(moment: MediaMoment): Boolean = runCatching {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val entry = AtomicFile(File(directory, "${System.currentTimeMillis()}-${UUID.randomUUID()}.json"))
        val bytes = moment.seekRequest()
            .put("title", moment.title).put("page", moment.pageUrl).put("thumbnail", moment.thumbnailJpeg)
            .toString().toByteArray()
        val stream = entry.startWrite()
        try {
            stream.write(bytes)
            entry.finishWrite(stream)
        } catch (failure: Exception) {
            entry.failWrite(stream)
            throw failure
        }
    }.isSuccess

    fun list(): List<MediaMoment> = directory.listFiles { file -> file.extension == "json" }
        .orEmpty().sortedByDescending(File::getName).mapNotNull { entry ->
            runCatching {
                check(entry.length() <= 112_000L)
                val values = JSONObject(AtomicFile(entry).readFully().toString(Charsets.UTF_8))
                MediaMoment(values.getString("title"), values.getString("page"), values.getString("frame"),
                    values.getDouble("seconds"), values.getString("thumbnail"), values.getString("kind"),
                    values.getInt("ordinal"), values.getString("domId"), values.getString("sourceId"))
            }.getOrNull()
        }
}
