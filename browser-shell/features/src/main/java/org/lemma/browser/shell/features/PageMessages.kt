// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

/** A new document owns a fresh counter, including a reload at the very same address. */
internal class PageMessages {
    private var shown = false
    var muted = false
        private set

    fun begin(): Boolean? {
        if (muted) return null
        val offerMute = shown
        shown = true
        return offerMute
    }

    fun mute() {
        if (shown) muted = true
    }
}
