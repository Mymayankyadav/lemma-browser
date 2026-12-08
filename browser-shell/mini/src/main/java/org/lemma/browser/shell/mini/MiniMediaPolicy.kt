// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

/**
 * Playback known to the existing tab owner. Gecko's ordinary Play callback does
 * not distinguish inline video from audio; null preserves playback with PiP.
 * A host that knows a player is audio-only supplies false for notification-only
 * playback. Fullscreen video supplies true.
 */
data class MiniPlaybackState(val playing: Boolean = false, val video: Boolean? = null) {
    val wantsPictureInPicture: Boolean get() = playing && video != false
}

/** A user-leave request must never reveal a hidden page or cover a lock/approval. */
internal fun miniPictureInPictureAllowed(
    playback: MiniPlaybackState,
    hasSelectedTab: Boolean,
    obscured: Boolean,
    phoneLocked: Boolean,
): Boolean = playback.wantsPictureInPicture && hasSelectedTab && !obscured && !phoneLocked
