// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

/**
 * A live page moves without navigating. Invalidate the old tree immediately, then the new tree
 * once the destination paints. Both the compositor and the view call this on the UI thread.
 */
internal class TransferredDocument(
    private val announce: () -> Unit,
    private val subscribe: (Runnable) -> Unit,
    private val unsubscribe: (Runnable) -> Unit,
    private val post: (Runnable) -> Unit,
    private val ownsPage: () -> Boolean,
    private val visible: () -> Boolean,
) : Runnable {
    private var posted = false
    private var closed = false

    fun attached() {
        announce()
        subscribe(this)
    }

    override fun run() {
        if (closed || posted) return
        posted = true
        // Gecko 145 iterates a live list of draw callbacks. Remove ours outside that iteration.
        post(Runnable {
            posted = false
            if (closed) return@Runnable
            if (!ownsPage()) {
                cancel()
            } else if (visible()) {
                cancel()
                announce()
            }
        })
    }

    fun cancel() {
        if (!closed) {
            closed = true
            unsubscribe(this)
        }
    }
}
