// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

internal enum class MiniGesture { MOVE, RESIZE, DIVIDER }

/** Keeps completion distinct from cancellation, including reentrant view cleanup. */
internal class MiniGestureSession(
    private val start: (MiniGesture) -> Unit,
    private val cancel: (MiniGesture) -> Unit,
) {
    var candidate: MiniGesture? = null
        private set
    var dragging = false
        private set

    fun track(gesture: MiniGesture?) {
        reset()
        candidate = gesture
    }

    fun begin(): Boolean {
        val gesture = candidate ?: return false
        if (!dragging) {
            dragging = true
            start(gesture)
        }
        return dragging
    }

    fun finish(completed: (MiniGesture) -> Unit) {
        val gesture = candidate.takeIf { dragging }
        // Finishing may render the window and call reset again. Clear only the
        // recognizer here; the controller still owns its live drag until completed.
        candidate = null
        dragging = false
        gesture?.let(completed)
    }

    fun reset() {
        val gesture = candidate.takeIf { dragging }
        candidate = null
        dragging = false
        gesture?.let(cancel)
    }
}
