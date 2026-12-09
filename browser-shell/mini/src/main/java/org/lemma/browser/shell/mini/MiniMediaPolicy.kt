// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

/**
 * Playback for the selected tab. Video evidence comes from a playing inline
 * element, fullscreen metadata, or the host's per-tab observer.
 */
data class MiniPlaybackState(val playing: Boolean = false, val video: Boolean? = null) {
    val wantsPictureInPicture: Boolean get() = playing && video == true
}

/** A user-leave request must never reveal a hidden page or cover a lock/approval. */
internal fun miniPictureInPictureAllowed(
    playback: MiniPlaybackState,
    hasSelectedTab: Boolean,
    obscured: Boolean,
    phoneLocked: Boolean,
): Boolean = playback.wantsPictureInPicture && hasSelectedTab && !obscured && !phoneLocked
