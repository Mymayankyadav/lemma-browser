// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** A validator for the unencoded representation stored in the destination file. */
internal class DownloadRange private constructor(
    private val address: String,
    private val header: String,
    private val validator: String,
    private val totalBytes: Long?,
) {
    fun request(offset: Long): Map<String, String> {
        if (offset <= 0 || totalBytes != null && offset >= totalBytes) return emptyMap()
        return mapOf("Range" to "bytes=$offset-", "If-Range" to validator, "Accept-Encoding" to "identity")
    }

    /** Only an exact, complete suffix may be appended to the retained file. */
    fun responseSize(address: String?, offset: Long, headers: Map<String, String>, length: Long?): Long? {
        if (address != this.address || !identityEncoding(headers)) return null
        if (headers[header]?.trim()?.let { it != validator } == true) return null
        val range = CONTENT_RANGE.matchEntire(headers["Content-Range"]?.trim().orEmpty()) ?: return null
        val start = range.groupValues[1].toLongOrNull() ?: return null
        val end = range.groupValues[2].toLongOrNull() ?: return null
        val total = range.groupValues[3].toLongOrNull() ?: return null
        return total.takeIf {
            start == offset && start < total && end == total - 1 &&
                (totalBytes == null || total == totalBytes) && (length == null || length == total - start)
        }
    }

    companion object {
        private val TAG = Regex("\"[\\x21\\x23-\\x7E]{0,512}\"")
        private val HTTP_DATE = Regex("[A-Z][a-z]{2}, [0-9]{2} [A-Z][a-z]{2} [0-9]{4} [0-9]{2}:[0-9]{2}:[0-9]{2} GMT")
        private val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)

        fun from(address: String?, replayAddress: String?, headers: Map<String, String>, totalBytes: Long?): DownloadRange? {
            if (address == null || address != replayAddress ||
                headers["Accept-Ranges"]?.split(',')?.any { it.trim().equals("bytes", ignoreCase = true) } != true ||
                !identityEncoding(headers)) return null
            val etag = headers["ETag"]?.trim()
            if (etag != null) return etag.takeIf(TAG::matches)?.let { DownloadRange(address, "ETag", it, totalBytes) }
            val modified = headers["Last-Modified"]?.trim() ?: return null
            val modifiedAt = httpDate(modified) ?: return null
            val responseAt = httpDate(headers["Date"]?.trim()) ?: return null
            if (Duration.between(modifiedAt, responseAt).seconds < 60) return null
            return DownloadRange(address, "Last-Modified", modified, totalBytes)
        }

        private fun httpDate(value: String?): ZonedDateTime? = value?.takeIf(HTTP_DATE::matches)?.let {
            runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()
        }

        private fun identityEncoding(headers: Map<String, String>): Boolean =
            headers["Content-Encoding"].let { it.isNullOrBlank() || it.trim().equals("identity", ignoreCase = true) }
    }
}
