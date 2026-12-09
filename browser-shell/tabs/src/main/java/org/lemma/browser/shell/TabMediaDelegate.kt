// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession

/** A closed tab cannot republish a queued media event during its Undo window. */
internal class TabMediaDelegate(
    private val delegate: MediaSession.Delegate?,
    withdraw: (MediaSession) -> Unit,
) : MediaSession.Delegate {
    private val retention = TabMediaRetention<MediaSession>({ it.pause() }, withdraw)

    fun setRetained(retained: Boolean) = retention.setRetained(retained)

    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
        if (retention.activated(mediaSession)) delegate?.onActivated(session, mediaSession)
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
        if (retention.activated(mediaSession)) delegate?.onPlay(session, mediaSession)
    }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
        if (!retention.retained) delegate?.onPause(session, mediaSession)
    }

    override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
        if (!retention.retained) delegate?.onMetadata(session, mediaSession, meta)
    }

    override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
        retention.ended(mediaSession)
        delegate?.onStop(session, mediaSession)
    }

    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
        retention.ended(mediaSession)
        delegate?.onDeactivated(session, mediaSession)
    }
}
