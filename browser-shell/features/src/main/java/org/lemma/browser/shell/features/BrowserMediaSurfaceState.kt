// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

/** Retains the host's orientation request while fullscreen overrides it. */
internal class FullscreenRotation {
    private var previous: Int? = null
    val locked: Boolean get() = previous != null

    fun toggle(current: Int, lockedOrientation: Int): Int {
        restore()?.let { return it }
        previous = current
        return lockedOrientation
    }

    fun restore(): Int? = previous.also { previous = null }
}

/** A command issued for one active Gecko media session and its last reported playback state. */
internal data class PipPlayback<Engine : Any>(val engine: Engine, val playing: Boolean) {
    enum class Action { PLAY, PAUSE }

    val action: Action get() = if (playing) Action.PAUSE else Action.PLAY

    fun matches(other: PipPlayback<Engine>?): Boolean =
        other != null && engine === other.engine && playing == other.playing
}
