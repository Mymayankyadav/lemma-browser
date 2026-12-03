// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

internal enum class B1TaskMove(val evidence: String) {
    MOVED("moved"),
    STOPPED("stopped"),
    DISPLAY_UNAVAILABLE("display-not-interactive-or-locked"),
    REFUSED("refused"),
    TASK_UNAVAILABLE("task-unavailable"),
}

/** Call from the same UI callback that samples device state. */
internal fun attemptB1TaskMove(stopped: Boolean, interactive: Boolean, locked: Boolean,
    move: () -> Boolean): B1TaskMove {
    if (stopped) return B1TaskMove.STOPPED
    if (!interactive || locked) return B1TaskMove.DISPLAY_UNAVAILABLE
    return try {
        if (move()) B1TaskMove.MOVED else B1TaskMove.REFUSED
    } catch (_: SecurityException) {
        B1TaskMove.REFUSED
    } catch (_: IllegalStateException) {
        B1TaskMove.TASK_UNAVAILABLE
    }
}
