// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.agent.media.webMediaAddress
import org.lemma.browser.rules.Decision
import java.net.URI
import java.util.Locale

internal enum class MediaOption { SITE_DOWNLOAD, SAVE_FILE, APP, CAPTIONS, MOMENT, LOOKUP, WHY }

private val mediaAddressInTitle = Regex(
    """(?i)\b(?:https?|ftp|file|blob|data|magnet):[^\s<>]+|\S*[.](?:mp4|webm|mp3|m4a|m3u8?|mpd)(?:[?#][^\s<>]*)?""",
)

internal fun mediaLookupTitle(title: String) = title.replace(mediaAddressInTitle, "").trim()

/** Owner document identity also covers HTTP pages whose policy keeps file saving off. */
internal fun mediaDocumentOrigin(uri: URI): URI {
    val scheme = uri.scheme.lowercase(Locale.ROOT)
    val port = if (uri.port >= 0) uri.port else if (scheme == "https") 443 else 80
    return URI(scheme, null, uri.host.lowercase(Locale.ROOT), port, null, null, null)
}

internal fun mediaDocumentAddress(value: String?) = webMediaAddress(value)?.toASCIIString()

/** Android Downloads gets the MIME type of the verified file regardless of its response label. */
internal fun mediaDownloadMime(suffix: String, video: Boolean) = when (suffix) {
    "mp4" -> if (video) "video/mp4" else "audio/mp4"
    "m4a" -> "audio/mp4"
    "webm" -> if (video) "video/webm" else "audio/webm"
    "mp3" -> "audio/mpeg"
    else -> error("Unverified media suffix")
}

internal fun mediaOptions(
    source: MediaSource,
    decision: Decision,
    siteDownload: Boolean,
    app: Boolean,
    captions: Boolean,
    lookup: Boolean,
): List<MediaOption> = buildList {
    if (source == MediaSource.DIRECT && decision in setOf(Decision.ASK_EVERY_TIME, Decision.ALLOW)) {
        if (siteDownload) add(MediaOption.SITE_DOWNLOAD)
        add(MediaOption.SAVE_FILE)
    }
    if (app) add(MediaOption.APP)
    if (captions) add(MediaOption.CAPTIONS)
    add(MediaOption.MOMENT)
    if (lookup && source == MediaSource.DIRECT) add(MediaOption.LOOKUP)
    if (source == MediaSource.STREAM || source == MediaSource.PROTECTED) add(MediaOption.WHY)
}
