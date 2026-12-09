// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension

/** A closed tab cannot republish a queued media event during its Undo window. */
internal class TabMediaDelegate(
    private val delegate: MediaSession.Delegate?,
    withdraw: (MediaSession) -> Unit,
) : MediaSession.Delegate {
    private val retention = TabMediaRetention<MediaSession>({ it.pause() }, withdraw)
    var mediaSession: MediaSession? = null
        private set
    var playing = false
        private set
    var fullscreenVideo = false
        private set
    var inlineVideo: TabInlineVideo? = null
        private set

    fun setRetained(retained: Boolean) = retention.setRetained(retained)

    fun bindInlineVideo(session: GeckoSession, extension: WebExtension) {
        if (inlineVideo == null) inlineVideo = TabInlineVideo.bind(session, extension)
    }

    fun closeInlineVideo() {
        inlineVideo?.close()
        inlineVideo = null
        mediaSession = null
        playing = false
        fullscreenVideo = false
    }

    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
        if (retention.activated(mediaSession)) {
            this.mediaSession = mediaSession
            delegate?.onActivated(session, mediaSession)
        }
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
        if (retention.activated(mediaSession)) {
            this.mediaSession = mediaSession
            playing = true
            delegate?.onPlay(session, mediaSession)
        }
    }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
        if (this.mediaSession === mediaSession) playing = false
        if (!retention.retained) delegate?.onPause(session, mediaSession)
    }

    override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
        if (!retention.retained) delegate?.onMetadata(session, mediaSession, meta)
    }

    override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
        retention.ended(mediaSession)
        clearPlayback(mediaSession)
        delegate?.onStop(session, mediaSession)
    }

    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
        retention.ended(mediaSession)
        clearPlayback(mediaSession)
        delegate?.onDeactivated(session, mediaSession)
    }

    override fun onFullscreen(
        session: GeckoSession, mediaSession: MediaSession, enabled: Boolean, meta: MediaSession.ElementMetadata?,
    ) {
        if (this.mediaSession === mediaSession) {
            fullscreenVideo = enabled && meta != null && (meta.videoTrackCount > 0 || meta.width > 0 && meta.height > 0)
        }
        if (!retention.retained) delegate?.onFullscreen(session, mediaSession, enabled, meta)
    }

    private fun clearPlayback(mediaSession: MediaSession) {
        if (this.mediaSession !== mediaSession) return
        this.mediaSession = null
        playing = false
        fullscreenVideo = false
    }
}
