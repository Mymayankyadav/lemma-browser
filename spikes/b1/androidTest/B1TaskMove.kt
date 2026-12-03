// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

internal enum class B1TaskMove(val evidence: String) {
    MOVED("moved"),
    STOPPED("stopped"),
    DISPLAY_UNAVAILABLE("display-not-interactive-or-locked"),
    REFUSED("refused"),
    TASK_UNAVAILABLE("task-unavailable"),
}

internal fun <Task> findOwnedB1Task(tasks: Iterable<Task>?, expectedId: Int, taskInfoId: (Task) -> Int?): Task? =
    tasks?.firstOrNull { task ->
        try {
            taskInfoId(task) == expectedId
        } catch (_: IllegalArgumentException) {
            // Android can remove an AppTask between listing it and reading its task info.
            false
        }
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

/** AppTask.moveToFront can reject a handle whose task was removed after lookup. */
internal fun attemptB1TaskReturn(stopped: Boolean, interactive: Boolean, locked: Boolean,
    moveToFront: () -> Unit): B1TaskMove = try {
    attemptB1TaskMove(stopped, interactive, locked) {
        moveToFront()
        true
    }
} catch (_: IllegalArgumentException) {
    B1TaskMove.TASK_UNAVAILABLE
}
