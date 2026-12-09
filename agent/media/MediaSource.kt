// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.media

import java.net.URI
import java.util.Locale

enum class MediaSource(val wireName: String) {
    DIRECT("direct"), STREAM("stream"), PROTECTED("protected"), UNKNOWN("unknown");

    companion object {
        private val directTypes = setOf("mp4", "webm", "mp3", "m4a")
        private val streamTypes = setOf("m3u", "m3u8", "mpd", "m4s", "cmfa", "cmfv", "ts", "ism", "isml")
        private val otherMediaTypes = setOf("m4v", "mov", "wav", "ogg", "oga", "ogv", "aac", "flac", "wma", "wmv", "asf")

        fun classify(address: String?, decoder: MediaSource, eme: Boolean = false): MediaSource {
            if (eme || decoder == PROTECTED) return PROTECTED
            val uri = webMediaAddress(address)
            if (decoder == STREAM || address?.startsWith("blob:", ignoreCase = true) == true ||
                uri?.extension() in streamTypes) return STREAM
            return if (decoder == DIRECT && uri?.extension() in directTypes) DIRECT else UNKNOWN
        }

        internal fun mayBeDownload(address: URI, mime: String? = null): Boolean {
            val type = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val path = address.extension()
            // .ts can identify TypeScript. Inspect the response before treating it as a transport stream.
            return path in directTypes || path in streamTypes && path != "ts" || path in otherMediaTypes ||
                type.startsWith("audio/") || type.startsWith("video/") ||
                type in setOf("application/ogg", "application/dash+xml", "application/x-mpegurl", "application/vnd.apple.mpegurl")
        }

        internal fun isDirectPath(uri: URI) = uri.extension() in directTypes
    }
}

fun webMediaAddress(value: String?): URI? = value?.takeIf { it.length in 1..8192 }?.let { address ->
    runCatching { URI(address) }.getOrNull()?.takeIf { uri ->
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
            uri.host != null && uri.rawUserInfo == null
    }
}

private fun URI.extension() = path.orEmpty().substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
