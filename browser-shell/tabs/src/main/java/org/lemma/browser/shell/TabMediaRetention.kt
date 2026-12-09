// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** Closing ends playback immediately, while Undo retains the live document and its history. */
internal class TabMediaRetention<Engine : Any>(
    private val pause: (Engine) -> Unit,
    private val withdraw: (Engine) -> Unit,
) {
    private var active: Engine? = null
    var retained = false
        private set

    fun activated(engine: Engine): Boolean {
        active = engine
        if (retained) silence(engine)
        return !retained
    }

    fun ended(engine: Engine) {
        if (active === engine) active = null
    }

    fun setRetained(value: Boolean) {
        if (value == retained) return
        retained = value
        if (value) active?.let(::silence)
        // Undo does not autoplay. The next owner-started play can publish controls again.
    }

    private fun silence(engine: Engine) {
        withdraw(engine)
        pause(engine)
    }
}
