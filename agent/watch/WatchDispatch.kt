// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

/** Native half of the Watch view transaction, advanced only by the current document's port. */
internal class WatchDispatch(private val recordAttempt: () -> Unit = {}) {
    private enum class Phase { ARMING, AUDITING, DISPATCHED, ENDED }
    private var phase = Phase.ARMING

    fun arm(authorized: Boolean, dispatch: () -> Boolean): Boolean {
        if (phase != Phase.ARMING) return false
        if (!authorized) {
            cancel()
            return false
        }
        phase = Phase.AUDITING
        try {
            recordAttempt()
        } catch (_: Exception) {
            cancel()
            return false
        }
        // The audit callback can synchronously retire the owner session.
        if (phase != Phase.AUDITING) return false
        phase = Phase.DISPATCHED
        if (dispatch()) return true
        cancel()
        return false
    }

    fun refuse(): Boolean = end(Phase.ARMING)

    fun finish(): Boolean = end(Phase.DISPATCHED)

    fun cancel() { phase = Phase.ENDED }

    private fun end(expected: Phase): Boolean {
        if (phase != expected) return false
        cancel()
        return true
    }
}
