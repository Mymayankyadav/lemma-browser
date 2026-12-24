// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

/**
 * B60: what the browser's Private window last said about its lock, for the other screens of this process that show
 * Private names. Without such a window there is no lock to follow. UI thread only.
 */
object PrivateNames {
    private val watchers = linkedSetOf<() -> Unit>()
    var locked = false
        private set

    fun report(locked: Boolean) {
        if (this.locked == locked) return
        this.locked = locked
        watchers.toList().forEach { it() }
    }

    fun watch(changed: () -> Unit): AutoCloseable {
        watchers += changed
        return AutoCloseable { watchers -= changed }
    }
}
