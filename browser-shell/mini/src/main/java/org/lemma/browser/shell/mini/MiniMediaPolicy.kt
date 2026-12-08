// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

/**
 * Playback known to the existing tab owner. Fullscreen video metadata or a
 * host playback observer can confirm video. Unclassified playback and known
 * audio use the media notification.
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
