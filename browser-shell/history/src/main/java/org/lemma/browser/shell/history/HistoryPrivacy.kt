// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

/**
 * The application installs one process-lifetime eraser at startup, even with collection paused.
 * It runs on the history writer. Return true only after fencing collection and erasing durable totals.
 * No address, title, range, identifier or visit list crosses this boundary.
 */
object HistoryPrivacy {
    private class Listener(val erase: () -> Boolean)
    private var listener: Listener? = null

    @JvmStatic @Synchronized fun install(erase: () -> Boolean): AutoCloseable {
        check(listener == null) { "A history eraser is already installed" }
        val registration = Listener(erase)
        listener = registration
        return AutoCloseable {
            synchronized(this) {
                if (listener === registration) listener = null
            }
        }
    }

    /** Erasure is irreversible, including if Room later fails or the owner undoes a visit deletion. */
    @Synchronized internal fun <T> delete(operation: () -> T): T {
        listener?.let { check(it.erase()) { "Local activity could not be cleared" } }
        return operation()
    }
}
