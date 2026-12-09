// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

object B40MediaSurfaceCheck {
    @JvmStatic fun main(args: Array<String>) {
        restoresRequestedOrientation()
        playbackActionsCheckTheirBoundSession()
        println("Fullscreen rotation restoration and PiP playback binding checks passed")
    }

    private fun restoresRequestedOrientation() {
        val rotate = FullscreenRotation()
        val automatic = -1
        val landscape = 0
        val locked = 14

        check(rotate.restore() == null)
        check(rotate.toggle(automatic, locked) == locked && rotate.locked)
        check(rotate.toggle(locked, locked) == automatic && !rotate.locked)

        check(rotate.toggle(landscape, locked) == locked)
        check(rotate.restore() == landscape && !rotate.locked)
        check(rotate.restore() == null)
    }

    private fun playbackActionsCheckTheirBoundSession() {
        val visibleMedia = Any()
        val anotherTab = Any()
        val paused = PipPlayback(visibleMedia, playing = false)
        val playing = PipPlayback(visibleMedia, playing = true)

        check(paused.action == PipPlayback.Action.PLAY && playing.action == PipPlayback.Action.PAUSE)
        check(playing.matches(PipPlayback(visibleMedia, playing = true)))
        check(!playing.matches(PipPlayback(anotherTab, playing = true)))
        check(!playing.matches(paused))
        check(!playing.matches(null))
    }
}
