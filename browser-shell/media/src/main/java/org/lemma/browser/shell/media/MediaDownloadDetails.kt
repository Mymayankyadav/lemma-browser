// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import org.lemma.browser.agent.media.webMediaAddress
import java.io.File
import java.util.UUID

internal class MediaDownloadDetails(
    val title: String,
    val video: Boolean,
    val pageOrigin: String,
    val licence: String?,
) {
    fun record(context: Context, savedFile: String, finalAddress: String): AtomicFile {
        val directory = File(context.noBackupFilesDir, "media-downloads")
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val record = AtomicFile(File(directory, "${UUID.randomUUID()}.json"))
        val source = webMediaAddress(finalAddress)?.let(::ruleOrigin)?.value ?: pageOrigin
        val entry = JSONObject().put("action", "media.save").put("saved", savedFile)
            .put("title", title).put("page_origin", pageOrigin).put("source_origin", source).put("licence_hint", licence)
        val descriptor = record.startWrite()
        try {
            descriptor.write(entry.toString().toByteArray())
            record.finishWrite(descriptor)
        } catch (failure: Exception) {
            record.failWrite(descriptor)
            throw failure
        }
        return record
    }
}
