// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.rules.Decision

internal enum class MediaOption { SITE_DOWNLOAD, SAVE_FILE, APP, CAPTIONS, MOMENT, LOOKUP, WHY }

private val mediaAddressInTitle = Regex(
    """(?i)\b(?:https?|ftp|file|blob|data|magnet):[^\s<>]+|\S*[.](?:mp4|webm|mp3|m4a|m3u8?|mpd)(?:[?#][^\s<>]*)?""",
)

internal fun mediaLookupTitle(title: String) = title.replace(mediaAddressInTitle, "").trim()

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
